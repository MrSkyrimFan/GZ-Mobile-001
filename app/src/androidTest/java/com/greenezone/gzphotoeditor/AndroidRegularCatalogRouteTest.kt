package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.ColorBand
import com.greenezone.gzphotoeditor.editor.ColorMix
import com.greenezone.gzphotoeditor.editor.RegularPrecisionChannelCurvesEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionColorMixerEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionCurveEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSaturationEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionColorGradeEdits
import com.greenezone.gzphotoeditor.editor.RegularPrecisionGradeRgb
import com.greenezone.gzphotoeditor.editor.RegularPrecisionToneEdits
import com.greenezone.gzphotoeditor.editor.RegularProfileEdits
import com.greenezone.gzphotoeditor.editor.RegularWhiteBalanceEdits
import com.greenezone.gzphotoeditor.editor.RegularWorkingProfile
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import com.greenezone.gzphotoeditor.editor.CropFrame
import com.greenezone.gzphotoeditor.editor.CropRatio
import com.greenezone.gzphotoeditor.editor.CurvePoints
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.EditDocumentCodec
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportWorkspace
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.LocalMask
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkRef
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.PendingExport
import com.greenezone.gzphotoeditor.editor.PendingExportJournal
import com.greenezone.gzphotoeditor.editor.PendingExportPhase
import com.greenezone.gzphotoeditor.editor.PendingImageRecipe
import com.greenezone.gzphotoeditor.editor.PhotoGeometry
import com.greenezone.gzphotoeditor.editor.PrivacyEdit
import com.greenezone.gzphotoeditor.editor.PrivacyKind
import com.greenezone.gzphotoeditor.editor.ProjectSaveIntent
import com.greenezone.gzphotoeditor.editor.ProjectSaveResult
import com.greenezone.gzphotoeditor.editor.ProjectStore
import com.greenezone.gzphotoeditor.editor.RegularBatchExportCodec
import com.greenezone.gzphotoeditor.editor.RegularBatchExport
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import com.greenezone.gzphotoeditor.editor.RegularRawCameraCapability
import com.greenezone.gzphotoeditor.editor.RegularCatalogAdjustments
import com.greenezone.gzphotoeditor.editor.RegularCatalogBackup
import com.greenezone.gzphotoeditor.editor.RegularCatalogBackupIo
import com.greenezone.gzphotoeditor.editor.RegularCatalogCodec
import com.greenezone.gzphotoeditor.editor.RegularCatalogStore
import com.greenezone.gzphotoeditor.editor.RegularCatalogXmp
import com.greenezone.gzphotoeditor.editor.RegularDetailEdits
import com.greenezone.gzphotoeditor.editor.RegularDevelopLook
import com.greenezone.gzphotoeditor.editor.RegularDevelopLooks
import com.greenezone.gzphotoeditor.editor.RegularJpegIptc
import com.greenezone.gzphotoeditor.editor.PrecisionPng16
import com.greenezone.gzphotoeditor.editor.PrecisionTiff16
import com.greenezone.gzphotoeditor.editor.PrecisionWorkingProfiles
import com.greenezone.gzphotoeditor.editor.RegularPrecisionFormat
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.SocialPreset
import com.greenezone.gzphotoeditor.editor.TextOverlay
import com.greenezone.gzphotoeditor.ui.CatalogBackupTags
import com.greenezone.gzphotoeditor.ui.CatalogMediaIdentity
import com.greenezone.gzphotoeditor.ui.CatalogPasteTags
import com.greenezone.gzphotoeditor.ui.CatalogSyncTags
import com.greenezone.gzphotoeditor.ui.CatalogXmpTags
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.PhotoExportRequest
import com.greenezone.gzphotoeditor.ui.RegularCatalogPanelTags as Tags
import com.greenezone.gzphotoeditor.ui.RegularCatalogStackTags as StackTags
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularCatalogRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun catalogMultipleImportPublishesVerifiedPhotosTogetherAndKeepsCurrentWork() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val protectedBytes = png(8, 27)
            val protected = fixture.createMedia(protectedBytes)
            val accepted = listOf(png(8, 43), png(8, 89), png(8, 127)).associateBy(fixture::createMedia)
            val invalidBytes = png(16, 203)
            val invalid = fixture.createMedia(invalidBytes)
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                val pickers = PickerResults()
                mount(host, fixture, pickers)
                tap("Options")
                tap("New Photo")
                deliver(pickers, ActivityResultContracts.PickVisualMedia::class.java, protected)
                val initial = awaitNative(fixture) { it.uri == protected }
                tap("Golden")
                val dirty = awaitNative(fixture) { it.ownerId == initial.ownerId && it.document != initial.document }
                openCatalog()
                awaitText("No photos in the catalog.")

                fun pick(uris: List<Uri>) {
                    compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.IMPORT_MULTIPLE)
                    panelAction(Tags.IMPORT_MULTIPLE)
                    compose.waitUntil(15_000) {
                        pickers.pendingContract == ActivityResultContracts.OpenMultipleDocuments::class.java
                    }
                    compose.runOnIdle { pickers.deliverMultiple(uris) }
                }
                pick(emptyList())
                awaitText("No photos in the catalog.")
                pick(listOf(accepted.keys.first(), invalid))
                awaitText("Choose an 8-bit JPEG or PNG, or a supported 16-bit sRGB or Display P3 PNG or TIFF. Use Import DNG photo for supported RAW originals.")
                assertTrue(fixture.catalog().query().isEmpty())
                assertEquals(dirty, fixture.native())

                pick(accepted.keys.toList() + accepted.keys.first())
                awaitText("3 photos added to the catalog.")
                val catalog = fixture.catalog()
                val items = catalog.query()
                assertEquals(3, items.size)
                assertEquals(3, items.map { it.sourceAssetId }.toSet().size)
                val assets = items.map { item ->
                    assertEquals(RegularCatalog.ItemOrigin.Original, item.origin)
                    assertEquals(EditDocument(), item.head.document())
                    requireNotNull(catalog.sourceAsset(item.sourceAssetId))
                }.associateBy { Uri.parse(it.uri) }
                assertEquals(accepted.keys, assets.keys)
                for ((uri, bytes) in accepted) {
                    val asset = assets.getValue(uri)
                    assertEquals(sha256(bytes), asset.sha256)
                    assertEquals(bytes.size.toLong(), asset.byteLength)
                    assertArrayEquals(bytes, fixture.read(uri))
                }
                assertEquals(dirty, fixture.native())
                assertArrayEquals(protectedBytes, fixture.read(protected))
                assertArrayEquals(invalidBytes, fixture.read(invalid))
            }
        }
    }

    @Test fun catalogImportsOneHundredVerifiedOriginalsAndReopensTheWholeList() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val protectedBytes = png(8, 12)
            val protected = fixture.createMedia(protectedBytes)
            val originals = (0 until 100).map { png(8, 30 + it) }.associateBy(fixture::createMedia)
            assertEquals(100, originals.size)
            lateinit var dirty: NativeRegularState
            lateinit var originalItems: List<RegularCatalog.Item>
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                val pickers = PickerResults()
                mount(host, fixture, pickers)
                tap("Options")
                tap("New Photo")
                deliver(pickers, ActivityResultContracts.PickVisualMedia::class.java, protected)
                val initial = awaitNative(fixture) { it.uri == protected }
                tap("Golden")
                dirty = awaitNative(fixture) { it.ownerId == initial.ownerId && it.document != initial.document }
                openCatalog()

                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.IMPORT_MULTIPLE)
                panelAction(Tags.IMPORT_MULTIPLE)
                compose.waitUntil(15_000) {
                    pickers.pendingContract == ActivityResultContracts.OpenMultipleDocuments::class.java
                }
                compose.runOnIdle { pickers.deliverMultiple(originals.keys.toList()) }
                awaitText("100 photos added to the catalog.")
                val catalog = fixture.catalog()
                originalItems = catalog.query()
                assertEquals(100, originalItems.size)
                assertEquals(100, originalItems.map { it.sourceAssetId }.toSet().size)
                assertTrue(originalItems.all {
                    it.origin == RegularCatalog.ItemOrigin.Original && it.head.document() == EditDocument()
                })
                assertEquals(dirty, fixture.native())
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                awaitText("Golden")
                assertEquals(dirty, fixture.native())
                val restored = fixture.catalog()
                assertEquals(originalItems, restored.query())
                openCatalog()
                val last = requireNotNull(originalItems.lastOrNull()).id
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(last))
                compose.onNodeWithTag(Tags.item(last)).assertIsDisplayed()
                select(last)
                assertEquals(dirty, fixture.native())

                val assets = restored.query().map { item -> requireNotNull(restored.sourceAsset(item.sourceAssetId)) }
                    .associateBy { Uri.parse(it.uri) }
                assertEquals(originals.keys, assets.keys)
                for ((uri, bytes) in originals) {
                    val asset = assets.getValue(uri)
                    assertEquals(sha256(bytes), asset.sha256)
                    assertEquals(bytes.size.toLong(), asset.byteLength)
                    assertArrayEquals(bytes, fixture.read(uri))
                }
                assertArrayEquals(protectedBytes, fixture.read(protected))
            }
        }
    }

    @Test fun catalogPreservesDirtyWorkAndReopensItsCopyAndOriginalThroughTheEditor() {
        routePhase("dirty-copy:fixture-start")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            routePhase("dirty-copy:source-preparation")
            val bytes = png(8, 32)
            val source = fixture.createMedia(bytes)
            val precision = fixture.createMedia(png(16, 32))
            val pickers = PickerResults()
            lateinit var edited: NativeRegularState
            lateinit var copy: RegularCatalog.Item
            lateinit var openedCopy: NativeRegularState

            routePhase("dirty-copy:primary-launch")
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                routePhase("dirty-copy:primary-mount")
                mount(host, fixture, pickers)
                routePhase("dirty-copy:primary-open-command")
                tap("Options")
                tap("New Photo")
                deliver(pickers, ActivityResultContracts.PickVisualMedia::class.java, source)
                routePhase("dirty-copy:await-initial-native")
                val blank = awaitNative(fixture) { it.uri == source }
                assertEquals(EditDocument(), blank.document)
                routePhase("dirty-copy:apply-look")
                tap("Golden")
                routePhase("dirty-copy:await-dirty-native")
                edited = awaitNative(fixture) { it.ownerId == blank.ownerId && it.document != blank.document }

                routePhase("dirty-copy:catalog-open-empty")
                openCatalog()
                awaitText("No photos in the catalog.")
                routePhase("dirty-copy:reject-precision-import")
                panelAction(Tags.IMPORT)
                deliver(pickers, ActivityResultContracts.OpenDocument::class.java, precision)
                awaitText("Choose an 8-bit JPEG or PNG, or a supported 16-bit sRGB or Display P3 PNG or TIFF. Use Import DNG photo for supported RAW originals.")
                routePhase("dirty-copy:verify-rejected-import")
                assertTrue(fixture.catalog().query().isEmpty())
                assertEquals(edited, fixture.native())

                routePhase("dirty-copy:add-current")
                panelAction(Tags.ADD_CURRENT)
                awaitText("Photo added to the catalog.")
                routePhase("dirty-copy:read-current-provenance")
                val sourceItem = fixture.catalog().query().single()
                val asset = requireNotNull(fixture.catalog().sourceAsset(sourceItem.sourceAssetId))
                assertEquals(RegularCatalog.ItemOrigin.Original, sourceItem.origin)
                assertEquals(edited.document, sourceItem.head.document())
                assertEquals(source.toString(), asset.uri)
                assertEquals(bytes.size.toLong(), asset.byteLength)
                assertEquals(sha256(bytes), asset.sha256)
                assertEquals(edited, fixture.native())

                routePhase("dirty-copy:create-virtual-copy")
                panelAction(Tags.COPY)
                compose.onNodeWithTag(Tags.NAME).performScrollTo().performTextReplacement("Catalog edit copy")
                panelAction(Tags.SUBMIT_NAME)
                awaitText("Virtual copy created.")
                routePhase("dirty-copy:read-copy-provenance")
                copy = fixture.catalog().query().single { it.id != sourceItem.id }
                assertEquals(RegularCatalog.ItemOrigin.VirtualCopy(sourceItem.id), copy.origin)
                assertEquals(sourceItem.sourceAssetId, copy.sourceAssetId)
                assertNotEquals(sourceItem.head.id, copy.head.id)
                assertEquals(edited.document, copy.head.document())
                assertEquals(edited, fixture.native())

                routePhase("dirty-copy:open-and-cancel")
                select(copy.id)
                panelAction(Tags.OPEN_EDITS)
                awaitText("Save this photo project, discard the unsaved changes, or cancel.")
                tap("Cancel")
                compose.onNodeWithTag(Tags.PANEL).assertIsDisplayed()
                compose.onNodeWithTag(Tags.item(copy.id)).assertIsSelected()
                assertEquals(edited, fixture.native())

                routePhase("dirty-copy:open-and-discard")
                panelAction(Tags.OPEN_EDITS)
                awaitText("Save this photo project, discard the unsaved changes, or cancel.")
                compose.onNodeWithText("Discard", substring = true).assertIsEnabled().performClick()
                routePhase("dirty-copy:await-copy-native")
                openedCopy = awaitNative(fixture) { it.ownerId != edited.ownerId && it.document == edited.document }
                routePhase("dirty-copy:verify-copy-editor")
                compose.onNodeWithTag(Tags.PANEL).assertDoesNotExist()
                assertEquals("regular-catalog:" + asset.id, openedCopy.sourceId)
                assertEquals(source, openedCopy.uri)
                assertEquals(edited.document, openedCopy.clean)
                assertNull(openedCopy.precision)
                assertArrayEquals(bytes, fixture.read(source))
                routePhase("dirty-copy:primary-close")
            }

            routePhase("dirty-copy:fresh-launch")
            ActivityScenario.launch(MainActivity::class.java).use { fresh ->
                routePhase("dirty-copy:fresh-mount")
                mount(fresh, fixture, PickerResults())
                routePhase("dirty-copy:await-fresh-editor")
                awaitText("Options")
                compose.onNodeWithTag("photo-tools").assertIsDisplayed()
                routePhase("dirty-copy:read-fresh-native")
                assertEquals(openedCopy, fixture.native())
                routePhase("dirty-copy:open-restored-catalog")
                openCatalog()
                awaitText("Catalog edit copy")
                select(copy.id)
                if (routeTracing()) {
                    routePhase("dirty-copy:original-target",
                        "item=" + copy.id + " version=" + copy.version + " source=" + copy.sourceAssetId +
                            " revision=" + copy.head.id + " priorOwner=" + openedCopy.ownerId +
                            " priorRoot=" + fixture.nativeRef() + " expectedOwner=distinct expectedRecipe=neutral")
                }
                routePhase("dirty-copy:open-original")
                panelAction(Tags.OPEN_ORIGINAL)
                routePhase("dirty-copy:original-dispatched")
                if (routeTracing()) {
                    val messages = listOf(
                        "Save this photo project, discard the unsaved changes, or cancel.",
                        "Opening photo…",
                        "Could not open the work",
                        "This catalog item changed or could not be verified. Your photo is unchanged.",
                        "The catalog source has changed.",
                        "Open catalog photos from the standalone Regular workspace."
                    )
                    val visible = messages.filter { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
                    val catalogShown = compose.onAllNodesWithTag(Tags.PANEL).fetchSemanticsNodes().isNotEmpty()
                    routePhase("dirty-copy:original-ui", "catalog=" + catalogShown + " messages=" + visible)
                }
                routePhase("dirty-copy:await-original-native")
                val reopenedOriginal = awaitNative(fixture) {
                    it.ownerId != openedCopy.ownerId && it.document == EditDocument()
                }
                if (routeTracing()) {
                    routePhase("dirty-copy:original-native-published",
                        "owner=" + reopenedOriginal.ownerId + " root=" + fixture.nativeRef())
                }
                assertEquals(openedCopy.sourceId, reopenedOriginal.sourceId)
                assertEquals(source, reopenedOriginal.uri)
                assertEquals(EditDocument(), reopenedOriginal.clean)
                assertEquals(edited.document, fixture.catalog().item(copy.id)?.head?.document())

                // A valid replacement with the same dimensions and encoding cannot
                // claim the previous asset identity or replace the current work.
                routePhase("dirty-copy:replace-provider-bytes")
                fixture.replace(source, png(8, 67))
                openCatalog()
                select(copy.id)
                panelAction(Tags.OPEN_EDITS)
                routePhase("dirty-copy:await-rejection")
                awaitText("The catalog source has changed.")
                assertEquals(reopenedOriginal, fixture.native())
                assertEquals(edited.document, fixture.catalog().item(copy.id)?.head?.document())
                routePhase("dirty-copy:fresh-close")
            }
            routePhase("dirty-copy:fixture-close")
        }
        routePhase("dirty-copy:finished")
    }

    @Test fun catalogPickerRegistersOrdinaryMediaWithoutOpeningIt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val bytes = png(8, 65)
            val source = fixture.createMedia(bytes)
            val pickers = PickerResults()
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, pickers)
                openCatalog()
                awaitText("No photos in the catalog.")
                panelAction(Tags.IMPORT)
                deliver(pickers, ActivityResultContracts.OpenDocument::class.java, null)
                awaitText("No photos in the catalog.")
                assertTrue(fixture.catalog().query().isEmpty())
                assertNull(fixture.native())

                panelAction(Tags.IMPORT)
                deliver(pickers, ActivityResultContracts.OpenDocument::class.java, source)
                awaitText("Photo added to the catalog.")
                assertNull(fixture.native())
                val item = fixture.catalog().query().single()
                assertEquals(EditDocument(), item.head.document())
                select(item.id)
                assertNull(fixture.native())
                panelAction(Tags.OPEN_EDITS)
                val opened = awaitNative(fixture) { it.uri == source }
                assertEquals(EditDocument(), opened.document)
                assertEquals("regular-catalog:" + item.sourceAssetId, opened.sourceId)
                assertArrayEquals(bytes, fixture.read(source))
            }
        }
    }

    @Test fun lateCatalogRevisionCannotPublishThroughAHeldNativeOpen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val currentSource = fixture.createMedia(png(8, 32))
            val catalogSource = fixture.createMedia(png(8, 65))
            val pickers = PickerResults()
            val armed = AtomicBoolean(false)
            val reached = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, pickers) {
                    if (armed.compareAndSet(true, false)) {
                        reached.complete(Unit)
                        release.await()
                    }
                }
                tap("Options")
                tap("New Photo")
                deliver(pickers, ActivityResultContracts.PickVisualMedia::class.java, currentSource)
                val initial = awaitNative(fixture) { it.uri == currentSource }
                tap("Golden")
                val dirty = awaitNative(fixture) { it.ownerId == initial.ownerId && it.document != initial.document }
                val priorRoot = requireNotNull(fixture.nativeRef())

                openCatalog()
                panelAction(Tags.IMPORT)
                deliver(pickers, ActivityResultContracts.OpenDocument::class.java, catalogSource)
                awaitText("Photo added to the catalog.")
                val target = fixture.catalog().query().single()
                select(target.id)
                armed.set(true)
                panelAction(Tags.OPEN_EDITS)
                awaitText("Save this photo project, discard the unsaved changes, or cancel.")
                compose.onNodeWithText("Discard", substring = true).assertIsEnabled().performClick()

                val changedRecipe = EditDocument(grade = Grade(exposure = .75f))
                try {
                    compose.waitUntil(15_000) { reached.isCompleted }
                    fixture.changeCatalog {
                        it.edit(target.id, target.version, UUID.randomUUID(), changedRecipe)
                    }
                    assertEquals(dirty, fixture.native())
                    assertEquals(priorRoot, fixture.nativeRef())
                } finally {
                    release.complete(Unit)
                }

                awaitText("This catalog item changed or could not be verified. Your photo is unchanged.")
                compose.onNodeWithTag(Tags.PANEL).assertIsDisplayed()
                compose.onNodeWithTag(Tags.item(target.id)).assertIsSelected()
                assertEquals(dirty, fixture.native())
                assertEquals(priorRoot, fixture.nativeRef())
                assertEquals(changedRecipe, fixture.catalog().item(target.id)?.head?.document())

                // The refreshed selection remains openable with its new exact revision.
                panelAction(Tags.OPEN_EDITS)
                awaitText("Save this photo project, discard the unsaved changes, or cancel.")
                compose.onNodeWithText("Discard", substring = true).assertIsEnabled().performClick()
                val opened = awaitNative(fixture) { it.ownerId != dirty.ownerId && it.uri == catalogSource }
                assertEquals(changedRecipe, opened.document)
                assertEquals("regular-catalog:" + target.sourceAssetId, opened.sourceId)
            }
        }
    }

    @Test fun catalogExportRejectsSameSizeReplacementAndColdRetryUsesFrozenBytes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val original = png(8, 32, stored = true)
            val replacement = png(8, 67, stored = true)
            assertEquals(original.size, replacement.size)
            assertNotEquals(sha256(original), sha256(replacement))
            val source = fixture.createMedia(original)
            val sentinel = "Existing destination bytes".toByteArray(Charsets.UTF_8)
            val destination = fixture.createMedia(sentinel)
            val firstPicker = PickerResults()
            lateinit var captured: PendingExport
            lateinit var opened: NativeRegularState

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, firstPicker)
                openCatalog()
                panelAction(Tags.IMPORT)
                deliver(firstPicker, ActivityResultContracts.OpenDocument::class.java, source)
                awaitText("Photo added to the catalog.")
                val target = fixture.catalog().query().single()
                select(target.id)
                panelAction(Tags.OPEN_EDITS)
                opened = awaitNative(fixture) { it.uri == source }
                assertEquals("regular-catalog:" + target.sourceAssetId, opened.sourceId)

                tap("Options")
                tap("Export image…")
                tap("JPEG · JPG  ▾")
                tap("PNG · Lossless")
                tap("Save PNG")
                compose.waitUntil(15_000) {
                    firstPicker.pendingContract == ActivityResultContracts.StartActivityForResult::class.java
                }
                captured = requireNotNull(fixture.pendingExport())
                assertEquals(opened.ownerId, captured.nativeOwnerId)
                assertFrozenCatalogRecipe(captured, source, original)

                fixture.replace(source, replacement)
                deliver(firstPicker, ActivityResultContracts.StartActivityForResult::class.java, destination)
                awaitRetry(fixture, captured.id)
                awaitText("Export failed: The catalog source has changed.")
                val failed = requireNotNull(fixture.pendingExport())
                assertEquals(PendingExportPhase.RETRY, failed.phase)
                assertEquals(captured.id, failed.id)
                assertEquals(captured.recipe, failed.recipe)
                assertArrayEquals(sentinel, fixture.read(destination))
                assertEquals(opened, fixture.native())

                tap("Retry export")
                compose.waitUntil(15_000) {
                    firstPicker.pendingContract == ActivityResultContracts.StartActivityForResult::class.java
                }
                val firstRetry = requireNotNull(fixture.pendingExport())
                assertNotEquals(captured.id, firstRetry.id)
                assertEquals(captured.recipe, firstRetry.recipe)
                deliver(firstPicker, ActivityResultContracts.StartActivityForResult::class.java, destination)
                awaitRetry(fixture, firstRetry.id)
                awaitText("Export failed: The catalog source has changed.")
                assertEquals(PendingExportPhase.RETRY, fixture.pendingExport()?.phase)
                assertArrayEquals(sentinel, fixture.read(destination))
                assertArrayEquals(replacement, fixture.read(source))
            }

            fixture.replace(source, original)
            val coldPicker = PickerResults()
            ActivityScenario.launch(MainActivity::class.java).use { fresh ->
                mount(fresh, fixture, coldPicker)
                awaitText("Retry export")
                assertFrozenCatalogRecipe(requireNotNull(fixture.pendingExport()), source, original)
                assertEquals(opened, fixture.native())
                tap("Retry export")
                compose.waitUntil(15_000) {
                    coldPicker.pendingContract == ActivityResultContracts.StartActivityForResult::class.java
                }
                assertEquals(captured.recipe, fixture.pendingExport()?.recipe)
                deliver(coldPicker, ActivityResultContracts.StartActivityForResult::class.java, destination)
                awaitText("Saved 3 × 2 • Original unchanged")
                assertNull(fixture.pendingExport())
                assertArrayEquals(original, fixture.read(source))
                val encoded = fixture.read(destination)
                val decoded = requireNotNull(BitmapFactory.decodeByteArray(encoded, 0, encoded.size))
                try {
                    assertEquals(3, decoded.width)
                    assertEquals(2, decoded.height)
                    val actual = IntArray(6)
                    decoded.getPixels(actual, 0, 3, 0, 0, 3, 2)
                    assertArrayEquals(intArrayOf(0xff20558a.toInt(), 0xff2b6095.toInt(),
                        0xff366ba0.toInt(), 0xff33689d.toInt(), 0xff3e73a8.toInt(),
                        0xff497eb3.toInt()), actual)
                } finally {
                    decoded.recycle()
                }
            }
        }
    }

    @Test fun currentCatalogEditsCreateAnIndependentColdOpenableCopyAndRejectSourceSubstitution() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val bytes = png(8, 32, stored = true)
            val otherBytes = png(8, 67, stored = true)
            assertEquals(bytes.size, otherBytes.size)
            assertNotEquals(sha256(bytes), sha256(otherBytes))
            val source = fixture.createMedia(bytes)
            val other = fixture.createMedia(otherBytes)
            val asset = RegularCatalog.SourceAsset(UUID.randomUUID(), source.toString(),
                sha256(bytes), bytes.size.toLong())
            val otherAsset = RegularCatalog.SourceAsset(UUID.randomUUID(), other.toString(),
                sha256(otherBytes), otherBytes.size.toLong())
            val parentId = UUID.randomUUID()
            val otherId = UUID.randomUUID()
            fixture.changeCatalog { initial ->
                val first = initial.importOriginal(asset, parentId, UUID.randomUUID(), "Original photo")
                    as RegularCatalog.Update.Accepted
                first.catalog.importOriginal(otherAsset, otherId, UUID.randomUUID(), "Other photo")
            }
            val parent = requireNotNull(fixture.catalog().item(parentId))
            val unrelated = requireNotNull(fixture.catalog().item(otherId))
            lateinit var edited: NativeRegularState
            lateinit var newCopy: RegularCatalog.Item
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                select(parentId)
                compose.onNodeWithTag(Tags.COPY_CURRENT_EDITS).assertDoesNotExist()
                panelAction(Tags.OPEN_EDITS)
                val opened = awaitNative(fixture) { it.uri == source && it.sourceId == "regular-catalog:" + asset.id }
                assertEquals(parent.head.document(), opened.document)
                tap("Golden")
                edited = awaitNative(fixture) { it.ownerId == opened.ownerId && it.document != opened.document }

                openCatalog()
                select(otherId)
                compose.onNodeWithTag(Tags.COPY_CURRENT_EDITS).assertDoesNotExist()
                select(parentId)
                panelAction(Tags.COPY_CURRENT_EDITS)
                val rejectedName = compose.onNodeWithTag(Tags.NAME).performScrollTo().assertIsDisplayed()
                rejectedName.performTextReplacement("Rejected substitution")
                rejectedName.assertTextContains("Rejected substitution")
                fixture.replace(source, otherBytes)
                val substituted = fixture.read(source)
                assertArrayEquals("Provider did not expose the replacement bytes", otherBytes, substituted)
                assertEquals(sha256(bytes), asset.sha256)
                routePhase("current-copy:replacement-visible",
                    "original=${asset.sha256},replacement=${sha256(substituted)},bytes=${substituted.size}")
                val submit = compose.onNodeWithTag(Tags.SUBMIT_NAME).assertIsDisplayed().assertIsEnabled()
                submit.performTouchInput { click(center) }
                routePhase("current-copy:submitted")
                val outcome = awaitCurrentCopyOutcome(fixture)
                assertEquals(listOf(parent, unrelated), fixture.catalog().query())
                assertEquals(edited, fixture.native())
                assertEquals("The catalog source has changed.", outcome)
                compose.onNodeWithTag(Tags.NAME).assertDoesNotExist()

                fixture.replace(source, bytes)
                assertArrayEquals(bytes, fixture.read(source))
                select(parentId)
                panelAction(Tags.COPY_CURRENT_EDITS)
                compose.onNodeWithTag(Tags.NAME).assertIsDisplayed().performTextReplacement("Current edit copy")
                compose.onNodeWithTag(Tags.SUBMIT_NAME).assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                awaitText("Virtual copy created from your current edits.")
                val stored = fixture.catalog()
                newCopy = stored.query().single { it.id != parentId && it.id != otherId }
                assertEquals("Current edit copy", newCopy.metadata.name)
                assertEquals(RegularCatalog.ItemOrigin.VirtualCopy(parentId), newCopy.origin)
                assertEquals(parent.sourceAssetId, newCopy.sourceAssetId)
                assertNotEquals(parent.head.id, newCopy.head.id)
                assertEquals(edited.document, newCopy.head.document())
                assertEquals(parent, stored.item(parentId))
                assertEquals(unrelated, stored.item(otherId))
                assertEquals(2, stored.sourceCount)
                assertEquals(edited, fixture.native())
            }
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                val recovered = awaitNative(fixture) { it.ownerId == edited.ownerId && it.document == edited.document }
                openCatalog()
                select(newCopy.id)
                panelAction(Tags.OPEN_EDITS)
                awaitText("Save this photo project, discard the unsaved changes, or cancel.")
                compose.onNodeWithText("Discard", substring = true).assertIsEnabled().performClick()
                val reopened = awaitNative(fixture) { it.ownerId != recovered.ownerId && it.uri == source }
                assertEquals(edited.document, reopened.document)
                assertEquals(edited.document, reopened.clean)
                assertEquals(recovered.sourceId, reopened.sourceId)
                assertEquals(parent, fixture.catalog().item(parentId))
                assertEquals(newCopy, fixture.catalog().item(newCopy.id))
            }
            assertArrayEquals(bytes, fixture.read(source))
            assertArrayEquals(otherBytes, fixture.read(other))
        }
    }

    @Test fun catalogRatingsFlagsAndTagsPersistAndFilterWithoutTouchingThePhoto() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val firstBytes = png(8, 17)
            val secondBytes = png(8, 83)
            val thirdBytes = png(8, 123)
            val firstSource = fixture.createCatalogDownload("Zulu", firstBytes)
            val secondSource = fixture.createCatalogDownload("beta", secondBytes)
            val thirdSource = fixture.createCatalogDownload("Alpha", thirdBytes)
            val pickers = PickerResults()
            lateinit var saved: RegularCatalog.Item
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, pickers)
                openCatalog()
                for ((i, source) in listOf(firstSource, secondSource, thirdSource).withIndex()) {
                    compose.onNodeWithTag(Tags.LIST).performScrollToKey("import")
                    panelAction(Tags.IMPORT)
                    deliver(pickers, ActivityResultContracts.OpenDocument::class.java, source)
                    compose.waitUntil(15_000) { fixture.catalog().query().size == i + 1 }
                }
                val baseline = fixture.catalog()
                fun itemFor(source: Uri) = baseline.query().single {
                    baseline.sourceAsset(it.sourceAssetId)?.uri == source.toString()
                }
                val first = itemFor(firstSource)
                val second = itemFor(secondSource)
                val third = itemFor(thirdSource)
                select(second.id)
                panelAction("regular-catalog-edit-details")
                panelAction("regular-catalog-rating")
                compose.onNodeWithTag("regular-catalog-rating-5").assertIsDisplayed().performClick()
                panelAction("regular-catalog-save-details")
                awaitText("Photo details saved.")
                val ratedSecond = requireNotNull(fixture.catalog().item(second.id))
                assertEquals(5, ratedSecond.metadata.rating)
                assertEquals(second.head, ratedSecond.head)
                select(first.id)
                panelAction("regular-catalog-edit-details")
                panelAction("regular-catalog-rating")
                compose.onNodeWithTag("regular-catalog-rating-3").assertIsDisplayed().performClick()
                panelAction("regular-catalog-flag")
                compose.onNodeWithTag("regular-catalog-flag-1").assertIsDisplayed().performClick()
                compose.onNodeWithTag("regular-catalog-tags").performScrollTo()
                    .performTextReplacement("Architecture, urban\nNight")
                panelAction("regular-catalog-save-details")
                awaitText("Photo details saved.")
                saved = requireNotNull(fixture.catalog().item(first.id))
                assertEquals(first.head, saved.head)
                assertEquals(first.sourceAssetId, saved.sourceAssetId)
                assertEquals(first.version + 1, saved.version)
                assertEquals(3, saved.metadata.rating)
                assertEquals(RegularCatalog.Flag.PICKED, saved.metadata.flag)
                assertEquals(setOf("architecture, urban", "night"), saved.metadata.tags)

                val list = compose.onNodeWithTag(Tags.LIST)
                fun itemIndex(id: UUID): Int =
                    list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey](Tags.item(id))

                fun assertOrder(vararg ordered: UUID) {
                    val indices = ordered.map(::itemIndex)
                    assertTrue("Expected mounted order: ${ordered.toList()}, indices: $indices",
                        indices.all { it >= 0 } && indices.zipWithNext().all { (a, b) -> b == a + 1 })
                }

                fun openSort() {
                    list.performScrollToKey("metadata-filters")
                    compose.onNodeWithTag(Tags.SORT).assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
                    awaitText("Sort photos")
                }

                fun sortAs(order: RegularCatalog.SortOrder) {
                    openSort()
                    compose.onNodeWithTag(Tags.sort(order)).assertIsDisplayed().assertIsEnabled()
                        .performTouchInput { click() }
                }

                val beforeSort = fixture.catalog().dehydrate()
                assertOrder(first.id, second.id, third.id)
                sortAs(RegularCatalog.SortOrder.TITLE)
                assertOrder(third.id, second.id, first.id)
                openSort()
                compose.onNodeWithTag(Tags.sort(RegularCatalog.SortOrder.TITLE)).assertIsSelected()
                tap("Cancel")
                assertOrder(third.id, second.id, first.id)
                sortAs(RegularCatalog.SortOrder.RATING)
                assertOrder(second.id, first.id, third.id)
                list.performScrollToKey(Tags.item(first.id))
                compose.onNodeWithTag(Tags.item(first.id)).assertIsDisplayed().assertIsSelected()
                sortAs(RegularCatalog.SortOrder.ADDED)
                assertOrder(first.id, second.id, third.id)
                assertEquals(beforeSort, fixture.catalog().dehydrate())

                compose.onNodeWithTag(Tags.LIST).performScrollToKey("metadata-filters")
                panelAction("regular-catalog-metadata-filter")
                compose.onNodeWithTag(Tags.SORT).assertIsNotEnabled()
                panelAction("regular-catalog-minimum")
                compose.onNodeWithTag("regular-catalog-minimum-3").assertIsDisplayed().performClick()
                panelAction("regular-catalog-filter-flag")
                // Any flag, Unflagged, Picked, Rejected.
                compose.onNodeWithTag("regular-catalog-filter-flag-2").assertIsDisplayed().performClick()
                val searchTag = "regular-catalog-search"
                compose.onNodeWithTag(searchTag).performScrollTo().performTextReplacement("  ArChItEcT  ")
                compose.onNodeWithTag("regular-catalog-filter-tags").performScrollTo().performTextReplacement("NIGHT")
                panelAction("regular-catalog-apply-filters")
                sortAs(RegularCatalog.SortOrder.RATING)
                assertOrder(saved.id)
                assertEquals(-1, itemIndex(second.id))
                assertEquals(-1, itemIndex(third.id))
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(saved.id))
                compose.onNodeWithTag(Tags.item(saved.id)).assertIsDisplayed().assertIsSelected()

                compose.onNodeWithTag(Tags.LIST).performScrollToKey("metadata-filters")
                panelAction("regular-catalog-metadata-filter")
                compose.onNodeWithTag(searchTag).performScrollTo().assertTextContains("ArChItEcT")
                    .performTextReplacement("Does not occur")
                tap("Cancel")
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(saved.id))
                compose.onNodeWithTag(Tags.item(saved.id)).assertIsDisplayed()

                compose.onNodeWithTag(Tags.LIST).performScrollToKey("metadata-filters")
                panelAction("regular-catalog-metadata-filter")
                compose.onNodeWithTag(searchTag).performScrollTo().assertTextContains("ArChItEcT")
                    .performTextReplacement("Does not occur")
                panelAction("regular-catalog-apply-filters")
                awaitText("No photos match these filters.")

                compose.onNodeWithTag(Tags.LIST).performScrollToKey("metadata-filters")
                panelAction("regular-catalog-metadata-filter")
                compose.onNodeWithTag(searchTag).performScrollTo().performTextReplacement("")
                panelAction("regular-catalog-apply-filters")
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(saved.id))
                compose.onNodeWithTag(Tags.item(saved.id)).assertIsDisplayed()

                compose.onNodeWithTag(Tags.LIST).performScrollToKey("metadata-filters")
                panelAction("regular-catalog-metadata-filter")
                compose.onNodeWithTag("regular-catalog-filter-tags").performScrollTo()
                    .performTextReplacement("Nonexistent")
                panelAction("regular-catalog-apply-filters")
                awaitText("No photos match these filters.")
                assertNull(fixture.native())
                assertArrayEquals(firstBytes, fixture.read(firstSource))
                assertArrayEquals(secondBytes, fixture.read(secondSource))
                assertArrayEquals(thirdBytes, fixture.read(thirdSource))
            }

            ActivityScenario.launch(MainActivity::class.java).use { fresh ->
                mount(fresh, fixture, PickerResults())
                openCatalog()
                select(saved.id)
                assertEquals(saved, fixture.catalog().item(saved.id))
                panelAction("regular-catalog-edit-details")
                val field = compose.onNodeWithTag("regular-catalog-tags").performScrollTo()
                field.assertTextContains("architecture, urban\nnight")
                field.performTextReplacement("Replace")
                fixture.changeCatalog {
                    it.renameItem(saved.id, saved.version, "Independent name")
                }
                panelAction("regular-catalog-save-details")
                awaitText("The catalog changed. Check the refreshed entries before trying again.")
                val renamed = requireNotNull(fixture.catalog().item(saved.id))
                assertEquals("Independent name", renamed.metadata.name)
                assertEquals(saved.metadata.tags, renamed.metadata.tags)
                assertEquals(saved.metadata.rating, renamed.metadata.rating)
                assertEquals(saved.metadata.flag, renamed.metadata.flag)
                assertEquals(saved.head, renamed.head)
                assertNull(fixture.native())
                assertArrayEquals(firstBytes, fixture.read(firstSource))
            }
        }
    }

    @Test fun catalogChecksCurrentBytesOfSeparateOriginalsAndPreservesEditingOwnership() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val bytes = png(8, 32, stored = true)
            val substitute = png(8, 67, stored = true)
            assertEquals(bytes.size, substitute.size)
            assertNotEquals(sha256(bytes), sha256(substitute))
            val source = fixture.createMedia(bytes)
            val matching = fixture.createMedia(bytes)
            val changed = fixture.createMedia(bytes)
            val unrelated = fixture.createMedia(substitute)
            fun asset(uri: Uri, content: ByteArray = bytes) =
                RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(content), content.size.toLong())
            val first = asset(source)
            val second = asset(matching)
            val third = asset(changed)
            val different = asset(unrelated, substitute)
            val firstId = UUID.randomUUID()
            val repeatedId = UUID.randomUUID()
            val secondId = UUID.randomUUID()
            val thirdId = UUID.randomUUID()
            val differentId = UUID.randomUUID()
            val virtualId = UUID.randomUUID()
            fixture.changeCatalog { start ->
                var current = start
                val originals = listOf(
                    Triple(first, firstId, "Original registration"),
                    Triple(first, repeatedId, "Same file registered again"),
                    Triple(second, secondId, "Separately stored duplicate"),
                    Triple(third, thirdId, "Replaceable duplicate"),
                    Triple(different, differentId, "Different bytes in the same dimensions")
                )
                for ((file, item, name) in originals) {
                    current = (current.importOriginal(file, item, UUID.randomUUID(), name)
                        as RegularCatalog.Update.Accepted).catalog
                }
                current.virtualCopy(firstId, 1, virtualId, UUID.randomUUID(), "Virtual copy of registration")
            }
            val savedCatalog = fixture.catalog().dehydrate()
            val keepEdits = "Save this photo project, discard the unsaved changes, or cancel."

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                select(firstId)
                panelAction(Tags.OPEN_ORIGINAL)
                val opened = awaitNative(fixture) { it.uri == source }
                tap("Golden")
                val dirty = awaitNative(fixture) { it.ownerId == opened.ownerId && it.document != opened.document }
                assertEquals("regular-catalog:" + first.id, dirty.sourceId)

                openCatalog()
                panelAction(Tags.FIND_DUPLICATES)
                awaitText("1 verified duplicate group")
                awaitText("3 registered sources with matching bytes")
                for (itemId in listOf(firstId, secondId, thirdId)) {
                    compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(itemId))
                    compose.onNodeWithTag(Tags.item(itemId)).assertIsDisplayed()
                }
                assertEquals(dirty, fixture.native())
                assertEquals(savedCatalog, fixture.catalog().dehydrate())

                // The catalog still records the old digest. Reading actual provider
                // bytes must remove this file from results even though its size matches.
                fixture.replace(changed, substitute)
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.CLOSE_DUPLICATES)
                panelAction(Tags.CLOSE_DUPLICATES)
                panelAction(Tags.FIND_DUPLICATES)
                awaitText("Files that changed or could not be read: 1")
                awaitText("2 registered sources with matching bytes")
                select(secondId)
                panelAction(Tags.OPEN_ORIGINAL)
                awaitText(keepEdits)
                tap("Cancel")
                assertEquals(dirty, fixture.native())
                compose.onNodeWithTag(Tags.item(secondId)).assertIsSelected()

                panelAction(Tags.OPEN_ORIGINAL)
                awaitText(keepEdits)
                compose.onNodeWithText("Discard", substring = true).assertIsEnabled().performClick()
                val adopted = awaitNative(fixture) { it.ownerId != dirty.ownerId && it.uri == matching }
                assertEquals("regular-catalog:" + second.id, adopted.sourceId)
                assertEquals(EditDocument(), adopted.document)
                assertEquals(savedCatalog, fixture.catalog().dehydrate())
                assertArrayEquals(bytes, fixture.read(source))
                assertArrayEquals(bytes, fixture.read(matching))
                assertArrayEquals(substitute, fixture.read(changed))
                assertArrayEquals(substitute, fixture.read(unrelated))
            }
        }
    }

    @Test fun catalogShowsDisjointFolderAndCollectionAndPreservesFolderAfterMoveCancel() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        Fixture(instrumentation.targetContext).use { fixture ->
            val folderBytes = png(8, 27)
            val collectionBytes = png(8, 54)
            val folderUri = fixture.createMedia(folderBytes)
            val collectionUri = fixture.createMedia(collectionBytes)
            val folderId = UUID.randomUUID()
            val otherFolderId = UUID.randomUUID()
            val folderPhoto = UUID.randomUUID()
            val collectionPhoto = UUID.randomUUID()
            val collectionId = UUID.randomUUID()
            fun accept(update: RegularCatalog.Update) = (update as RegularCatalog.Update.Accepted).catalog
            fun asset(uri: Uri, bytes: ByteArray) =
                RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(bytes), bytes.size.toLong())
            fixture.changeCatalog { initial ->
                var catalog = accept(initial.createFolder(folderId, "Source folder"))
                catalog = accept(catalog.createFolder(otherFolderId, "Destination folder"))
                catalog = accept(catalog.importOriginal(asset(folderUri, folderBytes), folderPhoto,
                    UUID.randomUUID(), "Folder photo", folderId = folderId))
                catalog = accept(catalog.importOriginal(asset(collectionUri, collectionBytes), collectionPhoto,
                    UUID.randomUUID(), "Collection photo", folderId = otherFolderId))
                catalog = accept(catalog.updateItem(folderPhoto, 1,
                    RegularCatalog.Metadata("Folder photo", rating = 4, favorite = true)))
                catalog = accept(catalog.updateItem(collectionPhoto, 1,
                    RegularCatalog.Metadata("Collection photo", rating = 5, favorite = true)))
                catalog = accept(catalog.createCollection(collectionId, "Selected collection"))
                catalog.setMembership(collectionId, 1, collectionPhoto, present = true)
            }
            val initial = fixture.catalog()
            assertEquals(listOf(folderPhoto), initial.query(RegularCatalog.Query(folderId = folderId)).map { it.id })
            assertEquals(listOf(collectionPhoto),
                initial.query(RegularCatalog.Query(collectionId = collectionId)).map { it.id })

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                val list = compose.onNodeWithTag(Tags.LIST)
                fun dialogAction(label: String) {
                    val button = compose.onNode(hasText(label, substring = false) and hasAnyAncestor(isDialog()))
                    if (!button.isDisplayed()) button.performScrollTo()
                    button.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                }
                fun chooseCollection(id: UUID?) {
                    list.performScrollToKey(Tags.FILTER)
                    panelAction(Tags.FILTER)
                    val choice = Tags.collection(id)
                    list.performScrollToKey(choice)
                    panelAction(choice)
                }
                fun showFolderAgain() {
                    awaitText("Catalog folders")
                    compose.onNode(hasText("Source folder", substring = false) and hasAnyAncestor(isDialog()))
                        .assertIsDisplayed()
                    assertEquals(initial.dehydrate(), fixture.catalog().dehydrate())
                }
                fun beginFolderMove() {
                    dialogAction("Move folder…")
                    awaitText("Move folder")
                    dialogAction("Destination folder")
                }

                list.performScrollToKey("catalog-folders")
                panelAction("regular-catalog-folders")
                dialogAction("Source folder")
                beginFolderMove()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                showFolderAgain()
                beginFolderMove()
                dialogAction("Cancel move")
                showFolderAgain()
                dialogAction("Show folder photos")
                list.performScrollToKey(Tags.item(folderPhoto))
                compose.onNodeWithTag(Tags.item(folderPhoto)).assertIsDisplayed()

                chooseCollection(collectionId)
                list.performScrollToKey("empty")
                compose.onNodeWithText("No photos match both this folder and collection. Choose All photos or another folder.")
                    .assertIsDisplayed()

                list.performScrollToKey("metadata-filters")
                panelAction("regular-catalog-metadata-filter")
                compose.onNodeWithTag("regular-catalog-filter-favorites").performScrollTo().assertIsOff()
                    .performTouchInput { click(center) }
                panelAction("regular-catalog-minimum")
                compose.onNodeWithTag("regular-catalog-minimum-4").assertIsDisplayed().performTouchInput { click(center) }
                panelAction("regular-catalog-apply-filters")
                list.performScrollToKey("metadata-filters")
                compose.onNodeWithText("2 filters active", substring = false).assertIsDisplayed()
                list.performScrollToKey("empty")
                compose.onNodeWithText("No photos match this folder, collection and filters together. Change one to broaden results.")
                    .assertIsDisplayed()

                chooseCollection(null)
                list.performScrollToKey(Tags.item(folderPhoto))
                compose.onNodeWithTag(Tags.item(folderPhoto)).assertIsDisplayed()
                compose.onNodeWithTag(Tags.item(collectionPhoto)).assertDoesNotExist()
                assertEquals(initial.dehydrate(), fixture.catalog().dehydrate())
                assertArrayEquals(folderBytes, fixture.read(folderUri))
                assertArrayEquals(collectionBytes, fixture.read(collectionUri))
            }
        }
    }

    @Test fun catalogMovesExistingPhotosTogetherAndRejectsAStaleGroup() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val originalBytes = png(8, 27)
            val uncheckedBytes = png(8, 54)
            val originalUri = fixture.createMedia(originalBytes)
            val uncheckedUri = fixture.createMedia(uncheckedBytes)
            val originalId = UUID.randomUUID()
            val copyId = UUID.randomUUID()
            val uncheckedId = UUID.randomUUID()
            val fromId = UUID.randomUUID()
            val toId = UUID.randomUUID()
            val collectionId = UUID.randomUUID()
            fun accept(update: RegularCatalog.Update) = (update as RegularCatalog.Update.Accepted).catalog
            fun asset(uri: Uri, bytes: ByteArray) =
                RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(bytes), bytes.size.toLong())
            fixture.changeCatalog { initial ->
                var catalog = accept(initial.createFolder(fromId, "Source folder", null))
                catalog = accept(catalog.createFolder(toId, "Destination folder", null))
                catalog = accept(catalog.importOriginal(asset(originalUri, originalBytes), originalId,
                    UUID.randomUUID(), "Move original", folderId = fromId))
                catalog = accept(catalog.virtualCopy(originalId, 1, copyId, UUID.randomUUID(), "Move copy"))
                catalog = accept(catalog.edit(copyId, 1, UUID.randomUUID(),
                    EditDocument(grade = Grade(exposure = .6f))))
                catalog = accept(catalog.importOriginal(asset(uncheckedUri, uncheckedBytes), uncheckedId,
                    UUID.randomUUID(), "Keep here", folderId = fromId))
                catalog = accept(catalog.createCollection(collectionId, "Independent collection"))
                catalog.setMembership(collectionId, 1, copyId, present = true)
            }

            fun enterFolders() {
                compose.onNodeWithTag(Tags.LIST).performScrollToKey("catalog-folders")
                panelAction("regular-catalog-folders")
                awaitText("Catalog folders")
            }

            fun dialogAction(label: String) {
                val node = compose.onNode(hasText(label, substring = false) and hasAnyAncestor(isDialog()))
                if (!node.isDisplayed()) node.performScrollTo()
                node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            }

            fun chooseGroup() {
                enterFolders()
                dialogAction("Move photos together…")
                awaitText("Choose photos to move")
                compose.onNodeWithTag("catalog-move-photo-$originalId").assertIsOn()
                compose.onNodeWithTag("catalog-move-photo-$copyId").assertIsOff().performClick().assertIsOn()
                compose.onNodeWithTag("catalog-move-photo-$uncheckedId").assertIsOff()
                dialogAction("Choose destination")
                dialogAction("Destination folder")
            }

            lateinit var moved: RegularCatalog
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                enterFolders()
                dialogAction("Source folder")
                dialogAction("Show folder photos")
                select(originalId)
                val initial = fixture.catalog()

                fun verifyCanceledMove() {
                    awaitText("Catalog folders")
                    compose.onNode(hasText("Source folder", substring = false) and hasAnyAncestor(isDialog()))
                        .assertIsDisplayed()
                    dialogAction("Close")
                    assertEquals(initial.dehydrate(), fixture.catalog().dehydrate())
                }

                chooseGroup()
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                verifyCanceledMove()
                chooseGroup()
                dialogAction("Cancel move")
                verifyCanceledMove()

                chooseGroup()
                fixture.changeCatalog { catalog ->
                    val stale = requireNotNull(catalog.item(copyId))
                    catalog.renameItem(copyId, stale.version, "Changed independently")
                }
                val updated = fixture.catalog()
                dialogAction("Move 2 photos here")
                awaitText("The catalog changed. Check the refreshed entries before trying again.")
                assertEquals(updated.dehydrate(), fixture.catalog().dehydrate())

                chooseGroup()
                dialogAction("Move 2 photos here")
                awaitText("2 photos moved.")
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(originalId))
                compose.onNodeWithTag(Tags.item(originalId)).assertIsDisplayed().assertIsSelected()
                compose.onNodeWithTag(Tags.item(uncheckedId)).assertDoesNotExist()
                moved = fixture.catalog()
                listOf(originalId, copyId).forEach { id ->
                    val old = requireNotNull(updated.item(id))
                    assertEquals(old.copy(folderId = toId, version = old.version + 1), moved.item(id))
                    assertEquals(updated.sourceAsset(old.sourceAssetId), moved.sourceAsset(old.sourceAssetId))
                }
                assertEquals(updated.item(uncheckedId), moved.item(uncheckedId))
                assertEquals(updated.collection(collectionId), moved.collection(collectionId))
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                enterFolders()
                dialogAction("Destination folder")
                dialogAction("Show folder photos")
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(copyId))
                compose.onNodeWithTag(Tags.item(copyId)).assertIsDisplayed()
                assertEquals(moved.dehydrate(), fixture.catalog().dehydrate())
                assertArrayEquals(originalBytes, fixture.read(originalUri))
                assertArrayEquals(uncheckedBytes, fixture.read(uncheckedUri))
            }
        }
    }

    @Test fun catalogFoldersKeepNamedOrganizationSeparateFromCollectionsAndOriginals() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val firstBytes = png(8, 27)
            val otherBytes = png(8, 54)
            val firstUri = fixture.createMedia(firstBytes)
            val otherUri = fixture.createMedia(otherBytes)
            val firstId = UUID.randomUUID()
            val otherId = UUID.randomUUID()
            val collectionId = UUID.randomUUID()
            fun asset(uri: Uri, bytes: ByteArray) =
                RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(bytes), bytes.size.toLong())
            fun accept(update: RegularCatalog.Update) = (update as RegularCatalog.Update.Accepted).catalog
            fixture.changeCatalog { initial ->
                val first = accept(initial.importOriginal(asset(firstUri, firstBytes), firstId, UUID.randomUUID(),
                    "First folder photo", EditDocument(grade = Grade(exposure = .5f))))
                val both = accept(first.importOriginal(asset(otherUri, otherBytes), otherId,
                    UUID.randomUUID(), "Outside photo"))
                val collection = accept(both.createCollection(collectionId, "Portfolio"))
                collection.setMembership(collectionId, 1, firstId, present = true)
            }
            val before = fixture.catalog()
            val addedBytes = png(8, 81)
            val addedUri = fixture.createMedia(addedBytes)
            val folderEntry = "regular-catalog-folders"

            fun enterFolders() {
                compose.onNodeWithTag(Tags.LIST).performScrollToKey("catalog-folders")
                panelAction(folderEntry)
                awaitText("Catalog folders")
            }

            fun dialogAction(label: String) {
                val node = compose.onNode(hasText(label, substring = false) and hasAnyAncestor(isDialog()))
                if (!node.isDisplayed()) node.performScrollTo()
                node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            }

            fun createFolder(name: String) {
                dialogAction("New folder…")
                compose.onNodeWithTag("catalog-folder-name").performTextReplacement(name)
                dialogAction("Create folder")
                awaitText("Folder created.")
            }

            lateinit var folder: RegularCatalog.Folder
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                enterFolders()
                dialogAction("New folder…")
                compose.onNodeWithTag("catalog-folder-name").performTextReplacement("Canceled")
                val canceled = requireNotNull(compose.onNodeWithText("Create folder", substring = false)
                    .fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.action)
                dialogAction("Cancel")
                dialogAction("New folder…")
                compose.onNodeWithTag("catalog-folder-name").performTextReplacement("Library")
                compose.runOnIdle { canceled() }
                assertEquals(before.dehydrate(), fixture.catalog().dehydrate())
                dialogAction("Create folder")
                awaitText("Folder created.")
                val root = fixture.catalog().folders().single()
                assertEquals("Library", root.name)

                enterFolders()
                dialogAction("Library")
                createFolder("Trips")
                folder = fixture.catalog().folders().single { it.parentId == root.id }
                select(firstId)
                enterFolders()
                dialogAction("Library")
                dialogAction("Trips")
                dialogAction("Move selected photo here")
                awaitText("Photo location updated.")
                assertEquals(folder.id, fixture.catalog().item(firstId)?.folderId)
                assertEquals(before.collection(collectionId), fixture.catalog().collection(collectionId))

                enterFolders()
                dialogAction("Library")
                dialogAction("Trips")
                compose.onNodeWithText("Remove empty folder…", substring = false).assertDoesNotExist()
                dialogAction("Rename folder…")
                compose.onNodeWithTag("catalog-folder-name").performTextReplacement("Road trips")
                dialogAction("Save name")
                awaitText("Folder renamed.")
                folder = requireNotNull(fixture.catalog().folder(folder.id))
                assertEquals("Road trips", folder.name)
            }

            val pickers = PickerResults()
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, pickers)
                openCatalog()
                enterFolders()
                dialogAction("Library")
                dialogAction("Road trips")
                dialogAction("Show folder photos")
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(firstId))
                compose.onNodeWithTag(Tags.item(firstId)).assertIsDisplayed()
                compose.onNodeWithTag(Tags.item(otherId)).assertDoesNotExist()
                val reopened = fixture.catalog()
                assertEquals(folder, reopened.folder(folder.id))
                assertEquals(before.item(firstId)?.head, reopened.item(firstId)?.head)
                assertEquals(before.item(firstId)?.sourceAssetId, reopened.item(firstId)?.sourceAssetId)
                assertEquals(before.item(otherId), reopened.item(otherId))
                assertEquals(before.collection(collectionId), reopened.collection(collectionId))
                assertArrayEquals(firstBytes, fixture.read(firstUri))
                assertArrayEquals(otherBytes, fixture.read(otherUri))

                compose.onNodeWithTag(Tags.LIST).performScrollToKey("import")
                panelAction(Tags.IMPORT)
                deliver(pickers, ActivityResultContracts.OpenDocument::class.java, addedUri)
                awaitText("Photo added to the catalog.")
                val added = fixture.catalog()
                val imported = added.query().single { it.id != firstId && it.id != otherId }
                assertEquals(addedUri.toString(), added.sourceAsset(imported.sourceAssetId)?.uri)
                assertEquals(folder.id, imported.folderId)
                assertEquals(setOf(firstId, imported.id),
                    added.query(RegularCatalog.Query(folderId = folder.id)).map { it.id }.toSet())
                assertEquals(setOf(firstId), added.collection(collectionId)?.itemIds)
                assertArrayEquals(addedBytes, fixture.read(addedUri))
            }
        }
    }

    @Test fun reportsAlreadyMatchingGroupRatingsFlagsAndLabelsWithoutChangingCatalogOrWork() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val firstBytes = png(8, 27)
            val secondBytes = png(8, 54)
            val firstUri = fixture.createMedia(firstBytes)
            val secondUri = fixture.createMedia(secondBytes)
            val first = UUID.randomUUID()
            val second = UUID.randomUUID()
            val checked = listOf(first, second)
            fun accepted(update: RegularCatalog.Update) = (update as RegularCatalog.Update.Accepted).catalog
            fun asset(uri: Uri, bytes: ByteArray) =
                RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(bytes), bytes.size.toLong())

            fixture.changeCatalog { initial ->
                val imported = accepted(initial.importOriginal(asset(firstUri, firstBytes), first,
                    UUID.randomUUID(), "Lakeshore"))
                val pair = accepted(imported.importOriginal(asset(secondUri, secondBytes), second,
                    UUID.randomUUID(), "Ridge", document = EditDocument(grade = Grade(exposure = -.4f))))
                fun matchingMetadata(item: RegularCatalog.Item) = item.metadata.copy(
                    rating = 4, flag = RegularCatalog.Flag.PICKED, colorLabel = RegularCatalog.ColorLabel.BLUE)
                val firstItem = requireNotNull(pair.item(first))
                val seededFirst = accepted(pair.updateItem(first, firstItem.version, matchingMetadata(firstItem)))
                val secondItem = requireNotNull(seededFirst.item(second))
                seededFirst.updateItem(second, secondItem.version, matchingMetadata(secondItem))
            }
            val before = fixture.verifiedCatalogSnapshot()
            assertNotNull(before.identity)
            val beforeData = before.catalog.dehydrate()
            for (id in checked) {
                val item = requireNotNull(before.catalog.item(id))
                assertEquals(4, item.metadata.rating)
                assertEquals(RegularCatalog.Flag.PICKED, item.metadata.flag)
                assertEquals(RegularCatalog.ColorLabel.BLUE, item.metadata.colorLabel)
            }

            fun applyMatchingChoice(
                actionTag: String, title: String, applyLabel: String, choiceTag: String, suffix: Int,
                choiceText: String, feedback: String
            ) {
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(actionTag)
                panelAction(actionTag)
                awaitText(title)
                val apply = compose.onNode(hasText(applyLabel, substring = false) and hasAnyAncestor(isDialog()))
                apply.assertIsNotEnabled()
                for (id in checked) {
                    compose.onNodeWithTag(Tags.collectionCandidate(id)).assertIsDisplayed().assertIsOff()
                        .performClick().assertIsOn()
                }
                apply.assertIsNotEnabled()
                panelAction(choiceTag)
                compose.onNodeWithTag("$choiceTag-$suffix").assertIsDisplayed().assertTextContains(choiceText)
                    .performClick()
                apply.assertIsEnabled().performClick()
                awaitText(feedback)
                compose.onNodeWithTag(Tags.STATUS).assertIsDisplayed().assertTextEquals(feedback)
                compose.onNodeWithText(title).assertDoesNotExist()
                val after = fixture.verifiedCatalogSnapshot()
                assertEquals(before.identity, after.identity)
                assertEquals(beforeData, after.catalog.dehydrate())
                assertArrayEquals(firstBytes, fixture.read(firstUri))
                assertArrayEquals(secondBytes, fixture.read(secondUri))
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                select(first)
                panelAction(Tags.OPEN_ORIGINAL)
                val opened = awaitNative(fixture) { it.uri == firstUri }
                val golden = hasText("Golden", substring = false) and isEnabled()
                compose.waitUntil(15_000) { compose.onAllNodes(golden).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(golden).assertIsDisplayed().performClick()
                val dirty = awaitNative(fixture) {
                    it.ownerId == opened.ownerId && it.document != opened.document && it.viewport == null
                }

                openCatalog()
                applyMatchingChoice(Tags.RATE_PHOTOS, "Rate photos", "Apply rating",
                    Tags.GROUP_RATING, 4, "4 stars", "The selected photos already match the chosen rating.")
                assertEquals(dirty, fixture.native())
                applyMatchingChoice(Tags.FLAG_PHOTOS, "Flag photos", "Apply flag",
                    Tags.GROUP_FLAG, 0, "Picked", "The selected photos already match the chosen flag.")
                assertEquals(dirty, fixture.native())
                applyMatchingChoice(Tags.LABEL_PHOTOS, "Label photos", "Apply label",
                    Tags.GROUP_LABEL, 4, "Blue", "The selected photos already match the chosen color label.")
                assertEquals(dirty, fixture.native())
            }
        }
    }

    @Test fun ratesCheckedCatalogPhotosTogetherWithoutChangingTheirEdits() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val firstBytes = png(8, 27)
            val otherBytes = png(8, 54)
            val firstUri = fixture.createMedia(firstBytes)
            val otherUri = fixture.createMedia(otherBytes)
            val first = UUID.randomUUID()
            val copy = UUID.randomUUID()
            val unchecked = UUID.randomUUID()
            val collection = UUID.randomUUID()
            fun accept(update: RegularCatalog.Update) = (update as RegularCatalog.Update.Accepted).catalog
            fun asset(uri: Uri, bytes: ByteArray) =
                RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(bytes), bytes.size.toLong())
            fixture.changeCatalog { initial ->
                var catalog = accept(initial.importOriginal(asset(firstUri, firstBytes), first,
                    UUID.randomUUID(), "Lakeshore"))
                catalog = accept(catalog.virtualCopy(first, 1, copy, UUID.randomUUID(), "Lakeshore detail"))
                catalog = accept(catalog.edit(copy, 1, UUID.randomUUID(), EditDocument(grade = Grade(exposure = .6f))))
                catalog = accept(catalog.importOriginal(asset(otherUri, otherBytes), unchecked,
                    UUID.randomUUID(), "Leave out"))
                catalog = accept(catalog.createCollection(collection, "Choose ratings"))
                catalog = accept(catalog.setMembership(collection, 1, first, present = true))
                catalog = accept(catalog.setMembership(collection, 2, copy, present = true))
                catalog.setMembership(collection, 3, unchecked, present = true)
            }
            val selected = setOf(first, copy)
            fun inDialog(label: String) = compose.onNode(hasText(label, substring = false) and hasAnyAncestor(isDialog()))
            fun showCollection() {
                val list = compose.onNodeWithTag(Tags.LIST)
                list.performScrollToKey(Tags.FILTER)
                panelAction(Tags.FILTER)
                list.performScrollToKey(Tags.collection(collection))
                panelAction(Tags.collection(collection))
            }
            fun chooseRating() {
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.RATE_PHOTOS)
                panelAction(Tags.RATE_PHOTOS)
                awaitText("Rate photos")
                inDialog("Apply rating").assertIsNotEnabled()
                selected.forEach { id ->
                    compose.onNodeWithTag(Tags.collectionCandidate(id)).assertIsOff().performClick().assertIsOn()
                }
                compose.onNodeWithTag(Tags.collectionCandidate(unchecked)).assertIsOff()
                inDialog("Apply rating").assertIsNotEnabled()
                compose.onNodeWithTag(Tags.GROUP_RATING).assertIsDisplayed().performClick()
                compose.onNodeWithTag("${Tags.GROUP_RATING}-4").assertIsDisplayed().performClick()
                inDialog("Apply rating").assertIsEnabled()
            }

            lateinit var dirty: NativeRegularState
            lateinit var expected: RegularCatalog.Snapshot
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                select(first)
                panelAction(Tags.OPEN_ORIGINAL)
                val opened = awaitNative(fixture) { it.uri == firstUri }
                val golden = hasText("Golden", substring = false) and isEnabled()
                compose.waitUntil(15_000) { compose.onAllNodes(golden).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(golden).assertIsDisplayed().performClick()
                dirty = awaitNative(fixture) { it.ownerId == opened.ownerId && it.document != opened.document }

                openCatalog()
                showCollection()
                val initial = fixture.catalog()
                chooseRating()
                inDialog("Cancel").assertIsEnabled().performClick()
                assertEquals(initial.dehydrate(), fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())

                chooseRating()
                fixture.changeCatalog { catalog ->
                    val item = requireNotNull(catalog.item(copy))
                    catalog.renameItem(copy, item.version, "Updated copy")
                }
                val afterExternalChange = fixture.catalog()
                val staleVersions = selected.associateWith { requireNotNull(initial.item(it)).version }
                assertEquals(RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE),
                    afterExternalChange.rateItems(staleVersions, 4))
                inDialog("Apply rating").assertIsEnabled().performClick()
                awaitText("The catalog changed. Check the refreshed entries before trying again.")
                assertEquals(afterExternalChange.dehydrate(), fixture.catalog().dehydrate())

                chooseRating()
                compose.onNodeWithTag(Tags.collectionCandidate(copy)).assertTextContains("Updated copy · Virtual copy")
                inDialog("Apply rating").assertIsEnabled().performClick()
                awaitText("Ratings updated.")
                expected = afterExternalChange.dehydrate().let { snapshot ->
                    snapshot.copy(items = snapshot.items.map { item ->
                        if (item.id in selected) item.copy(version = item.version + 1, metadata = item.metadata.copy(rating = 4))
                        else item
                    })
                }
                assertEquals(expected, fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                showCollection()
                selected.forEach { id ->
                    compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(id))
                    compose.onNodeWithTag(Tags.item(id)).assertIsDisplayed()
                }
                val reopened = fixture.catalog()
                assertEquals(expected, reopened.dehydrate())
                assertEquals(selected, reopened.query(RegularCatalog.Query(collectionId = collection, minimumRating = 4))
                    .map { it.id }.toSet())
                assertEquals(dirty, fixture.native())
                assertArrayEquals(firstBytes, fixture.read(firstUri))
                assertArrayEquals(otherBytes, fixture.read(otherUri))
            }
        }
    }

    @Test fun flagsCheckedCatalogPhotosWithoutChangingCurrentWorkOrRecipes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val firstBytes = png(8, 27)
            val typedBytes = catalogSrgbPng16(31_000)
            val uncheckedBytes = png(8, 54)
            val firstUri = fixture.createMedia(firstBytes)
            val typedUri = fixture.createMedia(typedBytes)
            val uncheckedUri = fixture.createMedia(uncheckedBytes)
            val first = UUID.randomUUID()
            val copy = UUID.randomUUID()
            val typed = UUID.randomUUID()
            val unchecked = UUID.randomUUID()
            val collection = UUID.randomUUID()
            val checked = listOf(first, copy, typed)
            val copyEdits = EditDocument(grade = Grade(exposure = .6f))
            val newerTypedEdits = EditDocument(grade = Grade(exposure = -.4f))
            val nativeName = "Native PNG"
            val updatedName = "Updated native PNG"
            fun accepted(update: RegularCatalog.Update) = (update as RegularCatalog.Update.Accepted).catalog
            fun asset(uri: Uri, bytes: ByteArray) =
                RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(bytes), bytes.size.toLong())
            fixture.changeCatalog { initial ->
                var catalog = accepted(initial.importOriginal(asset(firstUri, firstBytes), first,
                    UUID.randomUUID(), "Lakeshore"))
                catalog = accepted(catalog.virtualCopy(first, 1, copy, UUID.randomUUID(), "Lakeshore detail"))
                catalog = accepted(catalog.edit(copy, 1, UUID.randomUUID(), copyEdits))
                val nativeAsset = asset(typedUri, typedBytes).copy(png16Srgb = RegularCatalog.Png16Srgb(3, 2))
                catalog = accepted(catalog.importOriginal(nativeAsset, typed, UUID.randomUUID(), nativeName))
                catalog = accepted(catalog.importOriginal(asset(uncheckedUri, uncheckedBytes), unchecked,
                    UUID.randomUUID(), "Leave out"))
                catalog = accepted(catalog.createCollection(collection, "Choose flags"))
                checked.forEachIndexed { index, id ->
                    catalog = accepted(catalog.setMembership(collection, index + 1L, id, present = true))
                }
                catalog.setMembership(collection, 4L, unchecked, present = true)
            }
            fun inDialog(label: String) = compose.onNode(hasText(label, substring = false) and hasAnyAncestor(isDialog()))
            fun showCollection() {
                val list = compose.onNodeWithTag(Tags.LIST)
                list.performScrollToKey(Tags.FILTER)
                panelAction(Tags.FILTER)
                list.performScrollToKey(Tags.collection(collection))
                panelAction(Tags.collection(collection))
            }
            fun chooseFlag(flag: String, expectedNativeName: String = nativeName) {
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.FLAG_PHOTOS)
                panelAction(Tags.FLAG_PHOTOS)
                awaitText("Flag photos")
                inDialog("Apply flag").assertIsNotEnabled()
                compose.onNodeWithTag(Tags.collectionCandidate(typed)).assertTextContains(expectedNativeName)
                for (id in checked) {
                    compose.onNodeWithTag(Tags.collectionCandidate(id)).assertIsOff().performClick().assertIsOn()
                }
                compose.onNodeWithTag(Tags.collectionCandidate(unchecked)).assertIsOff()
                inDialog("Apply flag").assertIsNotEnabled()
                panelAction(Tags.GROUP_FLAG)
                val choices = listOf("Picked", "Rejected", "Unflagged")
                choices.forEachIndexed { index, label ->
                    compose.onNodeWithTag("${Tags.GROUP_FLAG}-$index").assertIsDisplayed().assertTextContains(label)
                }
                panelAction("${Tags.GROUP_FLAG}-${choices.indexOf(flag)}")
                inDialog("Apply flag").assertIsEnabled()
            }

            lateinit var dirty: NativeRegularState
            lateinit var expected: RegularCatalog.Snapshot
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                select(first)
                panelAction(Tags.OPEN_ORIGINAL)
                val opened = awaitNative(fixture) { it.uri == firstUri }
                val golden = hasText("Golden", substring = false) and isEnabled()
                compose.waitUntil(15_000) { compose.onAllNodes(golden).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(golden).assertIsDisplayed().performClick()
                dirty = awaitNative(fixture) { it.ownerId == opened.ownerId && it.document != opened.document }

                openCatalog()
                showCollection()
                val initial = fixture.catalog()
                chooseFlag("Rejected")
                inDialog("Cancel").assertIsEnabled().performClick()
                assertEquals(initial.dehydrate(), fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())

                chooseFlag("Picked")
                fixture.changeCatalog { catalog ->
                    val item = requireNotNull(catalog.item(typed))
                    val revised = accepted(catalog.edit(typed, item.version, UUID.randomUUID(), newerTypedEdits))
                    revised.renameItem(typed, requireNotNull(revised.item(typed)).version, updatedName)
                }
                val externallyChanged = fixture.catalog()
                assertNotEquals(initial.item(typed)?.head?.id, externallyChanged.item(typed)?.head?.id)
                assertEquals(initial.item(copy), externallyChanged.item(copy))
                inDialog("Apply flag").assertIsEnabled().performClick()
                awaitText("The catalog changed. Check the refreshed entries before trying again.")
                assertEquals(externallyChanged.dehydrate(), fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())

                chooseFlag("Picked", updatedName)
                inDialog("Apply flag").assertIsEnabled().performClick()
                awaitText("Flags updated.")
                expected = externallyChanged.dehydrate().let { snapshot ->
                    snapshot.copy(items = snapshot.items.map { item ->
                        if (item.id in checked) {
                            item.copy(version = item.version + 1, metadata = item.metadata.copy(flag = RegularCatalog.Flag.PICKED))
                        } else item
                    })
                }
                assertEquals(expected, fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                val options = compose.onNode(hasTestTag("workspace-options") and isEnabled())
                val canvas = compose.onNodeWithContentDescription("Photo editing canvas. Tap to hide or show tools.")
                compose.waitUntil(15_000) { options.isDisplayed() && canvas.isDisplayed() }
                openCatalog()
                showCollection()
                val list = compose.onNodeWithTag(Tags.LIST)
                list.performScrollToKey("metadata-filters")
                panelAction("regular-catalog-metadata-filter")
                panelAction("regular-catalog-filter-flag")
                // The filter has an Any flag choice before the single-photo flag values.
                compose.onNodeWithTag("regular-catalog-filter-flag-2").assertTextContains("Picked")
                    .assertIsDisplayed().performClick()
                panelAction("regular-catalog-apply-filters")
                compose.waitUntil(15_000) {
                    val indexForKey = list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
                    checked.all { indexForKey(Tags.item(it)) >= 0 } && indexForKey(Tags.item(unchecked)) == -1
                }
                for (id in checked) {
                    list.performScrollToKey(Tags.item(id))
                    compose.onNodeWithTag(Tags.item(id)).assertIsDisplayed()
                }
                assertEquals(expected, fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())
                assertArrayEquals(firstBytes, fixture.read(firstUri))
                assertArrayEquals(typedBytes, fixture.read(typedUri))
                assertArrayEquals(uncheckedBytes, fixture.read(uncheckedUri))
            }
        }
    }

    @Test fun addsCheckedPhotosToAnEmptyManualCollectionWithoutChangingThePhotos() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val originalBytes = png(8, 27)
            val uncheckedBytes = png(8, 54)
            val originalUri = fixture.createMedia(originalBytes)
            val uncheckedUri = fixture.createMedia(uncheckedBytes)
            val originalId = UUID.randomUUID()
            val copyId = UUID.randomUUID()
            val uncheckedId = UUID.randomUUID()
            val collectionId = UUID.randomUUID()
            val smartId = UUID.randomUUID()
            val name = "Weekend photos"
            fun accept(update: RegularCatalog.Update) = (update as RegularCatalog.Update.Accepted).catalog
            fun asset(uri: Uri, bytes: ByteArray) =
                RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(bytes), bytes.size.toLong())
            fixture.changeCatalog { initial ->
                var catalog = accept(initial.importOriginal(asset(originalUri, originalBytes), originalId,
                    UUID.randomUUID(), "Lakeshore"))
                catalog = accept(catalog.virtualCopy(originalId, 1, copyId, UUID.randomUUID(), "Lakeshore detail"))
                catalog = accept(catalog.edit(copyId, 1, UUID.randomUUID(), EditDocument(grade = Grade(exposure = .6f))))
                catalog = accept(catalog.importOriginal(asset(uncheckedUri, uncheckedBytes), uncheckedId,
                    UUID.randomUUID(), "Leave out"))
                catalog = accept(catalog.createCollection(collectionId, name))
                catalog.createSmartCollection(smartId, "Only five-star photos", RegularCatalog.SmartRule(minimumRating = 5))
            }

            fun showCollection(id: UUID?) {
                val list = compose.onNodeWithTag(Tags.LIST)
                list.performScrollToKey(Tags.FILTER)
                panelAction(Tags.FILTER)
                list.performScrollToKey(Tags.collection(id))
                panelAction(Tags.collection(id))
            }

            fun inDialog(label: String) = compose.onNode(hasText(label, substring = false) and hasAnyAncestor(isDialog()))
            fun choosePhotos() {
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.MANAGE_COLLECTION)
                panelAction(Tags.MANAGE_COLLECTION)
                awaitText("Manage collection")
                inDialog("Add photos…").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
                awaitText("Add photos to $name")
                inDialog("Add selected").assertIsNotEnabled()
                for (id in listOf(originalId, copyId)) {
                    compose.onNodeWithTag(Tags.collectionCandidate(id)).assertIsOff().performClick().assertIsOn()
                }
                compose.onNodeWithTag(Tags.collectionCandidate(uncheckedId)).assertIsOff()
            }

            lateinit var dirty: NativeRegularState
            lateinit var expected: RegularCatalog.Snapshot
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                select(originalId)
                panelAction(Tags.OPEN_ORIGINAL)
                val opened = awaitNative(fixture) { it.uri == originalUri }
                val golden = hasText("Golden", substring = false) and isEnabled()
                compose.waitUntil(15_000) { compose.onAllNodes(golden).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(golden).assertIsDisplayed().performClick()
                dirty = awaitNative(fixture) { it.ownerId == opened.ownerId && it.document != opened.document }

                openCatalog()
                showCollection(collectionId)
                awaitText("No photos in this collection.")
                val initial = fixture.catalog()

                choosePhotos()
                inDialog("Cancel").assertIsEnabled().performClick()
                awaitText("Manage collection")
                inDialog("Cancel").assertIsEnabled().performClick()
                assertEquals(initial.dehydrate(), fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())

                choosePhotos()
                fixture.changeCatalog { catalog ->
                    val copy = requireNotNull(catalog.item(copyId))
                    catalog.renameItem(copyId, copy.version, "Updated copy")
                }
                val current = fixture.catalog()
                val memberVersions = listOf(originalId, copyId).associateWith {
                    requireNotNull(initial.item(it)).version
                }
                val collection = requireNotNull(current.collection(collectionId))
                assertEquals(RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE),
                    current.addCollectionMembers(collectionId, collection.version, memberVersions))
                inDialog("Add selected").assertIsEnabled().performClick()
                awaitText("The catalog changed. Check the refreshed entries before trying again.")
                assertEquals(current.dehydrate(), fixture.catalog().dehydrate())

                choosePhotos()
                inDialog("Add selected").assertIsEnabled().performClick()
                awaitText("Selected photos added to the collection.")
                expected = current.dehydrate().let { snapshot ->
                    snapshot.copy(collections = snapshot.collections.map {
                        if (it.id == collectionId) it.copy(version = it.version + 2, itemIds = setOf(originalId, copyId))
                        else it
                    })
                }
                assertEquals(expected, fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                showCollection(collectionId)
                for (id in listOf(originalId, copyId)) {
                    compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(id))
                    compose.onNodeWithTag(Tags.item(id)).assertIsDisplayed()
                }
                compose.onNodeWithTag(Tags.item(uncheckedId)).assertDoesNotExist()
                assertEquals(expected, fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())
                assertArrayEquals(originalBytes, fixture.read(originalUri))
                assertArrayEquals(uncheckedBytes, fixture.read(uncheckedUri))
            }
        }
    }

    @Test fun manualCollectionMembershipIsEditableFromCatalogAndSurvivesColdReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val firstBytes = png(8, 27)
            val secondBytes = png(8, 54)
            val firstUri = fixture.createMedia(firstBytes)
            val secondUri = fixture.createMedia(secondBytes)
            val firstId = UUID.randomUUID()
            val secondId = UUID.randomUUID()
            val smartId = UUID.randomUUID()
            fun asset(uri: Uri, bytes: ByteArray) =
                RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(bytes), bytes.size.toLong())
            fun accept(update: RegularCatalog.Update) = (update as RegularCatalog.Update.Accepted).catalog
            fixture.changeCatalog { initial ->
                val first = accept(initial.importOriginal(asset(firstUri, firstBytes), firstId,
                    UUID.randomUUID(), "First collection photo"))
                val both = accept(first.importOriginal(asset(secondUri, secondBytes), secondId,
                    UUID.randomUUID(), "Second collection photo"))
                both.createSmartCollection(smartId, "Rule results", RegularCatalog.SmartRule(minimumRating = 1))
            }
            val initial = fixture.catalog().dehydrate()

            fun showCollection(id: UUID?) {
                val list = compose.onNodeWithTag(Tags.LIST)
                list.performScrollToKey(Tags.FILTER)
                panelAction(Tags.FILTER)
                list.performScrollToKey(Tags.collection(id))
                panelAction(Tags.collection(id))
            }

            fun retainedClick(tag: String): () -> Boolean = requireNotNull(
                compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.action
            )

            lateinit var dirty: NativeRegularState
            lateinit var manual: RegularCatalog.Collection
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                select(firstId)
                panelAction(Tags.OPEN_ORIGINAL)
                val opened = awaitNative(fixture) { it.uri == firstUri }
                val golden = hasText("Golden", substring = false) and isEnabled()
                compose.waitUntil(15_000) { compose.onAllNodes(golden).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(golden).assertIsDisplayed().performClick()
                dirty = awaitNative(fixture) { it.ownerId == opened.ownerId && it.document != opened.document }
                openCatalog()
                select(firstId)
                panelAction(Tags.ADD_MEMBERSHIP)
                awaitText("Add to collection")
                awaitText("No manual collections yet.")
                compose.onNodeWithTag(Tags.membershipCollection(smartId)).assertDoesNotExist()
                panelAction(Tags.CREATE_COLLECTION)
                compose.onNodeWithTag(Tags.SUBMIT_NAME).assertIsNotEnabled()
                compose.onNodeWithTag(Tags.NAME).performTextReplacement("Canceled draft")
                val canceledSubmit = retainedClick(Tags.SUBMIT_NAME)
                panelAction(Tags.CANCEL_NAME)
                assertEquals(initial, fixture.catalog().dehydrate())

                panelAction(Tags.ADD_MEMBERSHIP)
                panelAction(Tags.CREATE_COLLECTION)
                compose.onNodeWithTag(Tags.NAME).performTextReplacement("Portfolio")
                compose.runOnIdle { canceledSubmit() }
                compose.onNodeWithTag(Tags.NAME).assertIsDisplayed()
                assertEquals(initial, fixture.catalog().dehydrate())
                panelAction(Tags.SUBMIT_NAME)
                awaitText("Collection created.")
                manual = fixture.catalog().collections().single { it.rule == null }
                assertEquals("Portfolio", manual.name)
                assertEquals(setOf(firstId), manual.itemIds)
                assertEquals(dirty, fixture.native())

                showCollection(null)
                select(secondId)
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(firstId))
                val selectFirst = retainedClick(Tags.item(firstId))
                panelAction(Tags.ADD_MEMBERSHIP)
                val addFromOldSelection = retainedClick(Tags.membershipCollection(manual.id))
                compose.runOnIdle {
                    selectFirst()
                    addFromOldSelection()
                }
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(firstId))
                compose.onNodeWithTag(Tags.item(firstId)).assertIsSelected()
                compose.onNodeWithTag(Tags.CLOSE).assertIsEnabled()
                assertEquals(manual, fixture.catalog().collection(manual.id))

                select(secondId)
                panelAction(Tags.ADD_MEMBERSHIP)
                awaitText("Add to collection")
                fixture.changeCatalog { it.renameCollection(manual.id, manual.version, "Renamed portfolio") }
                panelAction(Tags.membershipCollection(manual.id))
                awaitText("The catalog changed. Check the refreshed entries before trying again.")
                val renamed = requireNotNull(fixture.catalog().collection(manual.id))
                assertEquals("Renamed portfolio", renamed.name)
                assertEquals(manual.version + 1, renamed.version)
                assertEquals(setOf(firstId), renamed.itemIds)

                panelAction(Tags.ADD_MEMBERSHIP)
                panelAction(Tags.membershipCollection(manual.id))
                awaitText("Photo added to the collection.")
                manual = requireNotNull(fixture.catalog().collection(manual.id))
                assertEquals(renamed.version + 1, manual.version)
                assertEquals(setOf(firstId, secondId), manual.itemIds)
                assertEquals(dirty, fixture.native())
            }

            val added = fixture.catalog()
            val archive = fixture.createMedia(byteArrayOf())
            runBlocking {
                RegularCatalogBackupIo(fixture.contextFor(context), 56L * 1024 * 1024)
                    .publish(added, archive, editorSource = firstUri)
            }
            assertEquals(added.dehydrate(), RegularCatalogCodec.read(fixture.read(archive).inputStream()).catalog.dehydrate())

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                showCollection(manual.id)
                select(secondId)
                panelAction(Tags.ADD_MEMBERSHIP)
                compose.onNodeWithTag(Tags.membershipCollection(manual.id)).assertIsNotEnabled()
                compose.onNodeWithTag(Tags.membershipCollection(smartId)).assertDoesNotExist()
                tap("Cancel")
                panelAction(Tags.REMOVE_MEMBERSHIP)
                awaitText("Photo removed from the collection.")
                val retained = fixture.catalog().dehydrate()
                val after = retained.collections.single { it.id == manual.id }
                assertEquals(manual.version + 1, after.version)
                assertEquals(setOf(firstId), after.itemIds)
                assertEquals(initial.items, retained.items)
                assertEquals(initial.sources, retained.sources)
                assertEquals(initial.collections.single(), retained.collections.single { it.id == smartId })
                assertEquals(dirty, fixture.native())
                assertArrayEquals(firstBytes, fixture.read(firstUri))
                assertArrayEquals(secondBytes, fixture.read(secondUri))
            }
        }
    }

    @Test fun emptyManualCollectionCanBeCreatedWithoutASelectedPhotoAndReopened() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val original = png(8, 27)
            val uri = fixture.createMedia(original)
            val itemId = UUID.randomUUID()
            val smartId = UUID.randomUUID()
            val source = RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(original),
                original.size.toLong())
            fixture.changeCatalog { initial ->
                val photo = (initial.importOriginal(source, itemId, UUID.randomUUID(), "Portfolio original")
                    as RegularCatalog.Update.Accepted).catalog
                photo.createSmartCollection(smartId, "Only five-star photos", RegularCatalog.SmartRule(minimumRating = 5))
            }
            val initial = fixture.catalog().dehydrate()
            val name = "Empty portfolio"
            lateinit var dirty: NativeRegularState
            lateinit var collection: RegularCatalog.Collection
            lateinit var withEmpty: RegularCatalog.Snapshot

            fun showCollection(id: UUID?) {
                val list = compose.onNodeWithTag(Tags.LIST)
                list.performScrollToKey(Tags.FILTER)
                panelAction(Tags.FILTER)
                list.performScrollToKey(Tags.collection(id))
                panelAction(Tags.collection(id))
            }

            val nameField = compose.onNodeWithTag(Tags.NAME)
            val create = compose.onNodeWithTag(Tags.SUBMIT_NAME)
            val cancel = compose.onNodeWithTag(Tags.CANCEL_NAME)
            fun openEmptyCollectionForm() {
                val tag = "regular-catalog-create-empty-collection"
                compose.onNodeWithTag(Tags.LIST).performScrollToNode(hasTestTag(tag))
                compose.onNodeWithTag(tag).assertTextContains("New collection…")
                panelAction(tag)
                awaitText("New collection")
                compose.onNode(hasAnyAncestor(isDialog()) and hasText("Collection name", substring = false))
                    .assertIsDisplayed()
                create.assertTextContains("Create").assertIsNotEnabled()
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                select(itemId)
                panelAction(Tags.OPEN_ORIGINAL)
                val opened = awaitNative(fixture) { it.uri == uri }
                val golden = hasText("Golden", substring = false) and isEnabled()
                compose.waitUntil(15_000) { compose.onAllNodes(golden).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(golden).assertIsDisplayed().performClick()
                dirty = awaitNative(fixture) { it.ownerId == opened.ownerId && it.document != opened.document }

                openCatalog()
                showCollection(smartId)
                awaitText("No photos in this collection.")
                compose.onNodeWithTag(Tags.item(itemId)).assertDoesNotExist()
                compose.onNodeWithTag(Tags.ADD_MEMBERSHIP).assertDoesNotExist()
                openEmptyCollectionForm()
                nameField.performTextReplacement("Canceled collection")
                cancel.assertIsDisplayed().assertIsEnabled().performClick()
                nameField.assertDoesNotExist()
                assertEquals(initial, fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())

                openEmptyCollectionForm()
                nameField.performTextReplacement(name)
                create.assertIsDisplayed().assertIsEnabled().performClick()
                compose.waitUntil(15_000) { fixture.catalog().collections().any { it.name == name } }
                collection = fixture.catalog().collections().single { it.name == name }
                assertNull(collection.rule)
                assertTrue(collection.itemIds.isEmpty())
                withEmpty = initial.copy(collections = initial.collections + collection,
                    allocatedIds = initial.allocatedIds + collection.id)
                assertEquals(withEmpty, fixture.catalog().dehydrate())
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.FILTER)
                compose.waitUntil(15_000) {
                    compose.onAllNodes(hasTestTag(Tags.FILTER) and hasText(name, substring = false))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                awaitText("No photos in this collection.")
                assertEquals(dirty, fixture.native())
                assertArrayEquals(original, fixture.read(uri))
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                showCollection(collection.id)
                awaitText("No photos in this collection.")
                assertEquals(withEmpty, fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())
                showCollection(null)
                select(itemId)
                panelAction(Tags.ADD_MEMBERSHIP)
                awaitText("Add to collection")
                panelAction(Tags.membershipCollection(collection.id))
                awaitText("Photo added to the collection.")
                val member = requireNotNull(fixture.catalog().collection(collection.id))
                assertEquals(collection.copy(version = collection.version + 1, itemIds = setOf(itemId)), member)
                assertEquals(withEmpty.copy(collections = withEmpty.collections.map {
                    if (it.id == collection.id) member else it
                }), fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())
                assertArrayEquals(original, fixture.read(uri))
            }
        }
    }

    @Test fun manualCollectionRenameAndRemovalKeepTheCatalogPhotosAndEditsAcrossReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val bytes = png(8, 42)
            val source = fixture.createMedia(bytes)
            val originalId = UUID.randomUUID()
            val copyId = UUID.randomUUID()
            val collectionId = UUID.randomUUID()
            val otherId = UUID.randomUUID()
            val smartId = UUID.randomUUID()
            val copyEdits = EditDocument(grade = Grade(exposure = -.35f))
            val asset = RegularCatalog.SourceAsset(UUID.randomUUID(), source.toString(), sha256(bytes), bytes.size.toLong())
            fun accept(update: RegularCatalog.Update) = (update as RegularCatalog.Update.Accepted).catalog
            fun addMember(catalog: RegularCatalog, collection: UUID, item: UUID): RegularCatalog =
                accept(catalog.setMembership(collection, requireNotNull(catalog.collection(collection)).version, item, true))
            fixture.changeCatalog { empty ->
                val original = accept(empty.importOriginal(asset, originalId, UUID.randomUUID(), "Street original"))
                val copy = accept(original.virtualCopy(originalId, 1, copyId, UUID.randomUUID(), "Street alternate",
                    EditDocument(grade = Grade(exposure = .25f))))
                val edited = accept(copy.edit(copyId, 1, UUID.randomUUID(), copyEdits))
                val target = accept(edited.createCollection(collectionId, "Street selections"))
                val selected = addMember(addMember(target, collectionId, originalId), collectionId, copyId)
                val other = accept(selected.createCollection(otherId, "Keep this collection"))
                addMember(other, otherId, originalId)
                    .createSmartCollection(smartId, "Rating rule", RegularCatalog.SmartRule(minimumRating = 3))
            }
            val seed = fixture.catalog().dehydrate()
            val originalCollection = seed.collections.single { it.id == collectionId }
            val renamedName = "Sélection finale"
            val removed = seed.copy(collections = seed.collections.filterNot { it.id == collectionId })

            fun showCollection(id: UUID?) {
                val list = compose.onNodeWithTag(Tags.LIST)
                list.performScrollToKey(Tags.FILTER)
                panelAction(Tags.FILTER)
                list.performScrollToKey(Tags.collection(id))
                panelAction(Tags.collection(id))
            }
            fun manage() {
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.MANAGE_COLLECTION)
                panelAction(Tags.MANAGE_COLLECTION)
            }
            fun retainedClick(tag: String): () -> Boolean = requireNotNull(
                compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.action
            )
            fun expectFilter(name: String) {
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.FILTER)
                compose.onNodeWithTag(Tags.FILTER).assertTextEquals(name)
            }

            fun openRestoredCatalog() {
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("photo-tools", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                }
                openCatalog()
            }

            lateinit var dirty: NativeRegularState
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                select(originalId)
                panelAction(Tags.OPEN_ORIGINAL)
                val active = awaitNative(fixture) { it.uri == source }
                val golden = hasText("Golden", substring = false) and isEnabled()
                compose.waitUntil(15_000) { compose.onAllNodes(golden).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(golden).assertIsDisplayed().performClick()
                dirty = awaitNative(fixture) { it.ownerId == active.ownerId && it.document != active.document }

                openCatalog()
                showCollection(smartId)
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.EDIT_SMART)
                compose.onNodeWithTag(Tags.EDIT_SMART).assertIsDisplayed()
                compose.onNodeWithTag(Tags.MANAGE_COLLECTION).assertDoesNotExist()
                showCollection(collectionId)
                select(copyId)
                manage()
                compose.onNodeWithTag(Tags.SAVE_MANUAL_COLLECTION).assertIsNotEnabled()
                compose.onNodeWithTag(Tags.MANUAL_COLLECTION_NAME).performTextReplacement("Canceled name")
                val canceledSave = retainedClick(Tags.SAVE_MANUAL_COLLECTION)
                panelAction(Tags.CANCEL_MANUAL_COLLECTION)
                manage()
                compose.onNodeWithTag(Tags.MANUAL_COLLECTION_NAME).performTextReplacement(renamedName)
                compose.runOnIdle { assertTrue(canceledSave()) }
                compose.onNodeWithTag(Tags.MANUAL_COLLECTION_NAME).assertIsDisplayed()
                assertEquals(seed, fixture.catalog().dehydrate())

                val externalName = "Concurrent name"
                fixture.changeCatalog { it.renameCollection(collectionId, originalCollection.version, externalName) }
                panelAction(Tags.SAVE_MANUAL_COLLECTION)
                awaitText("The catalog changed. Check the refreshed entries before trying again.")
                val external = originalCollection.copy(version = originalCollection.version + 1, name = externalName)
                assertEquals(external, fixture.catalog().collection(collectionId))
                expectFilter(externalName)
                manage()
                compose.onNodeWithTag(Tags.MANUAL_COLLECTION_NAME).performTextReplacement(renamedName)
                panelAction(Tags.SAVE_MANUAL_COLLECTION)
                awaitText("Collection renamed.")
                expectFilter(renamedName)
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(copyId))
                compose.onNodeWithTag(Tags.item(copyId)).assertIsSelected()
                val renamedCatalog = fixture.catalog().dehydrate()
                assertEquals(seed.copy(collections = seed.collections.map {
                    if (it.id == collectionId) external.copy(version = external.version + 1, name = renamedName) else it
                }), renamedCatalog)
                assertEquals(dirty, fixture.native())
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openRestoredCatalog()
                val list = compose.onNodeWithTag(Tags.LIST)
                list.performScrollToKey(Tags.FILTER)
                panelAction(Tags.FILTER)
                list.performScrollToKey(Tags.collection(otherId))
                val selectOther = retainedClick(Tags.collection(otherId))
                list.performScrollToKey(Tags.collection(collectionId))
                panelAction(Tags.collection(collectionId))
                expectFilter(renamedName)
                val beforeRemoval = fixture.catalog().dehydrate()
                manage()
                panelAction(Tags.REMOVE_MANUAL_COLLECTION)
                awaitText("Remove collection?")
                val canceledRemove = retainedClick(Tags.CONFIRM_REMOVE_MANUAL_COLLECTION)
                panelAction(Tags.CANCEL_MANUAL_COLLECTION)
                manage()
                panelAction(Tags.REMOVE_MANUAL_COLLECTION)
                compose.runOnIdle { assertTrue(canceledRemove()) }
                compose.onNodeWithTag(Tags.CONFIRM_REMOVE_MANUAL_COLLECTION).assertIsDisplayed()
                val staleRemove = retainedClick(Tags.CONFIRM_REMOVE_MANUAL_COLLECTION)
                compose.runOnIdle {
                    assertTrue(selectOther())
                    assertTrue(staleRemove())
                }
                expectFilter("Keep this collection")
                compose.onNodeWithTag(Tags.CONFIRM_REMOVE_MANUAL_COLLECTION).assertDoesNotExist()
                assertEquals(beforeRemoval, fixture.catalog().dehydrate())

                showCollection(collectionId)
                select(copyId)
                manage()
                panelAction(Tags.REMOVE_MANUAL_COLLECTION)
                panelAction(Tags.CONFIRM_REMOVE_MANUAL_COLLECTION)
                awaitText("Collection removed. Its photos and edits are still in the catalog.")
                expectFilter("All photos")
                list.performScrollToKey(Tags.item(copyId))
                compose.onNodeWithTag(Tags.item(copyId)).assertIsSelected()
                val after = fixture.catalog()
                assertEquals(removed, after.dehydrate())
                assertEquals(RegularCatalog.Update.Rejected(RegularCatalog.Rejection.ID_COLLISION),
                    after.createCollection(collectionId, "Reused collection ID"))
                assertEquals(RegularCatalog.Update.Rejected(RegularCatalog.Rejection.WRONG_COLLECTION_KIND),
                    after.deleteManualCollection(smartId, requireNotNull(after.collection(smartId)).version))
                assertEquals(dirty, fixture.native())
                assertArrayEquals(bytes, fixture.read(source))
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openRestoredCatalog()
                expectFilter("All photos")
                panelAction(Tags.FILTER)
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.collection(otherId))
                compose.onNodeWithTag(Tags.collection(collectionId)).assertDoesNotExist()
                panelAction(Tags.collection(null))
                select(copyId)
                panelAction(Tags.OPEN_EDITS)
                awaitText("Save this photo project, discard the unsaved changes, or cancel.")
                compose.onNodeWithText("Discard", substring = true).assertIsEnabled().performClick()
                val reopened = awaitNative(fixture) { it.ownerId != dirty.ownerId && it.uri == source && it.document == copyEdits }
                assertEquals(copyEdits, reopened.document)
                assertEquals(removed, fixture.catalog().dehydrate())
                assertArrayEquals(bytes, fixture.read(source))
            }
        }
    }

    @Test fun smartCollectionSurvivesColdNavigationAndTracksLiveDetailsWithoutTouchingCurrentEdits() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val originalBytes = png(8, 32)
            val otherBytes = png(8, 67)
            val originalUri = fixture.createMedia(originalBytes)
            val otherUri = fixture.createMedia(otherBytes)
            fun asset(uri: Uri, content: ByteArray) =
                RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(content), content.size.toLong())
            val originalAsset = asset(originalUri, originalBytes)
            val otherAsset = asset(otherUri, otherBytes)
            val originalId = UUID.randomUUID()
            val otherId = UUID.randomUUID()
            val manualId = UUID.randomUUID()
            val folderId = UUID.randomUUID()
            fun accept(result: RegularCatalog.Update) = (result as RegularCatalog.Update.Accepted).catalog
            fixture.changeCatalog { start ->
                var catalog = accept(start.createFolder(folderId, "Night archive"))
                catalog = accept(catalog.importOriginal(
                    originalAsset, originalId, UUID.randomUUID(), "Night market", folderId = folderId
                ))
                catalog = accept(catalog.importOriginal(otherAsset, otherId, UUID.randomUUID(), "Day market"))
                catalog = accept(catalog.updateItem(originalId, 1,
                    RegularCatalog.Metadata("Night market", 4, RegularCatalog.Flag.PICKED, setOf("night"))))
                catalog = accept(catalog.updateItem(otherId, 1,
                    RegularCatalog.Metadata("Day market", 5, RegularCatalog.Flag.PICKED, setOf("day"))))
                catalog = accept(catalog.createCollection(manualId, "Manual photos"))
                catalog.setMembership(manualId, 1, otherId, true)
            }
            val originalItem = requireNotNull(fixture.catalog().item(originalId))
            val otherItem = requireNotNull(fixture.catalog().item(otherId))
            lateinit var dirty: NativeRegularState
            lateinit var smart: RegularCatalog.Collection

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                select(originalId)
                panelAction(Tags.OPEN_ORIGINAL)
                val opened = awaitNative(fixture) { it.uri == originalUri }
                tap("Golden")
                dirty = awaitNative(fixture) { it.ownerId == opened.ownerId && it.document != opened.document }
                openCatalog()
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.CREATE_SMART)
                panelAction(Tags.CREATE_SMART)
                val nameField = "regular-catalog-smart-name"
                compose.onNodeWithTag(nameField).performTextReplacement("Picked nights")
                panelAction("regular-catalog-smart-minimum")
                compose.onNodeWithTag("regular-catalog-smart-minimum-4").assertIsDisplayed().performClick()
                panelAction("regular-catalog-smart-flag")
                compose.onNodeWithTag("regular-catalog-smart-flag-2").assertIsDisplayed().performClick()
                compose.onNodeWithTag("regular-catalog-smart-tags").performScrollTo().performTextReplacement("Night")
                panelAction("regular-catalog-smart-save")
                awaitText("Smart collection saved.")
                smart = fixture.catalog().collections().single { it.rule != null }
                assertEquals("Picked nights", smart.name)
                assertEquals(1L, smart.version)
                assertEquals(RegularCatalog.SmartRule(4, RegularCatalog.Flag.PICKED, setOf("night")), smart.rule)
                assertEquals(listOf(originalId), fixture.catalog().query(RegularCatalog.Query(smart.id)).map { it.id })
                assertEquals(dirty, fixture.native())
            }

            ActivityScenario.launch(MainActivity::class.java).use { fresh ->
                mount(fresh, fixture, PickerResults())
                awaitText("Golden")
                assertEquals(dirty, fixture.native())
                openCatalog()
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.FILTER)
                panelAction(Tags.FILTER)
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.collection(smart.id))
                panelAction(Tags.collection(smart.id))
                assertEquals(smart, fixture.catalog().collection(smart.id))
                fun openFolders() {
                    compose.onNodeWithTag(Tags.LIST).performScrollToKey("catalog-folders")
                    panelAction("regular-catalog-folders")
                    awaitText("Catalog folders")
                }
                fun closeFolders() {
                    compose.onNode(hasText("Close", substring = false) and hasAnyAncestor(isDialog()))
                        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                }
                val selectedFolderPhoto = compose.onNodeWithText("Selected photo · Night market", substring = false)
                val removeFromFolder = compose.onNodeWithText("Remove photo from its folder", substring = false)

                select(originalId)
                openFolders()
                removeFromFolder.performScrollTo().assertIsDisplayed().assertIsEnabled()
                selectedFolderPhoto.assertIsDisplayed()
                closeFolders()
                panelAction("regular-catalog-edit-details")
                panelAction("regular-catalog-rating")
                compose.onNodeWithTag("regular-catalog-rating-3").assertIsDisplayed().performClick()
                panelAction("regular-catalog-save-details")
                awaitText("Photo details saved.")
                compose.onNodeWithTag(Tags.LIST).performScrollToKey("empty")
                awaitText("No photos in this collection.")
                compose.onNodeWithTag(Tags.item(originalId)).assertDoesNotExist()
                openFolders()
                compose.onNodeWithTag("catalog-folder-$folderId").assertIsDisplayed()
                selectedFolderPhoto.assertDoesNotExist()
                removeFromFolder.assertDoesNotExist()
                closeFolders()
                val changed = requireNotNull(fixture.catalog().item(originalId))
                assertEquals(folderId, changed.folderId)
                assertEquals(originalItem.head, changed.head)
                assertEquals(originalItem.sourceAssetId, changed.sourceAssetId)
                assertEquals(originalItem.metadata.copy(rating = 3), changed.metadata)
                assertEquals(smart, fixture.catalog().collection(smart.id))

                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.EDIT_SMART)
                panelAction(Tags.EDIT_SMART)
                panelAction("regular-catalog-smart-minimum")
                compose.onNodeWithTag("regular-catalog-smart-minimum-3").assertIsDisplayed().performClick()
                panelAction("regular-catalog-smart-save")
                awaitText("Smart collection saved.")
                val editedRule = requireNotNull(fixture.catalog().collection(smart.id))
                assertEquals(smart.version + 1, editedRule.version)
                assertEquals(listOf(originalId), fixture.catalog().query(RegularCatalog.Query(smart.id)).map { it.id })
                assertEquals(changed, fixture.catalog().item(originalId))

                val list = compose.onNodeWithTag(Tags.LIST)
                val nameField = compose.onNodeWithTag("regular-catalog-smart-name")
                val saveTag = "regular-catalog-smart-save"
                val confirmDeleteTag = "regular-catalog-smart-confirm-delete"
                fun retainedClick(tag: String): () -> Boolean = requireNotNull(compose.onNodeWithTag(tag)
                    .assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                fun openSmartEditor() {
                    list.performScrollToKey(Tags.EDIT_SMART)
                    panelAction(Tags.EDIT_SMART)
                }

                openSmartEditor()
                nameField.performTextReplacement("Canceled nights")
                val canceledSave = retainedClick(saveTag)
                tap("Cancel")
                openSmartEditor()
                nameField.performTextReplacement("Renamed nights")
                compose.runOnIdle { assertTrue(canceledSave()) }
                nameField.assertIsDisplayed().assertTextContains("Renamed nights")
                assertEquals(editedRule, fixture.catalog().collection(smart.id))
                panelAction(saveTag)
                awaitText("Smart collection saved.")
                val renamed = editedRule.copy(name = "Renamed nights", version = editedRule.version + 1)
                assertEquals(renamed, fixture.catalog().collection(smart.id))
                assertEquals(listOf(originalId), fixture.catalog().query(RegularCatalog.Query(smart.id)).map { it.id })
                assertEquals(changed, fixture.catalog().item(originalId))

                openSmartEditor()
                nameField.performTextReplacement("Stale local name")
                fixture.changeCatalog {
                    it.updateSmartCollection(renamed.id, renamed.version, "Independent nights",
                        requireNotNull(renamed.rule))
                }
                panelAction(saveTag)
                awaitText("The catalog changed. Check the refreshed entries before trying again.")
                val independent = renamed.copy(name = "Independent nights", version = renamed.version + 1)
                assertEquals(independent, fixture.catalog().collection(smart.id))
                assertEquals(dirty, fixture.native())

                fun requestRemove() {
                    openSmartEditor()
                    panelAction("regular-catalog-smart-delete")
                }
                requestRemove()
                val canceledDelete = retainedClick(confirmDeleteTag)
                compose.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                compose.onNodeWithTag(confirmDeleteTag).assertDoesNotExist()
                requestRemove()
                compose.runOnIdle { assertTrue(canceledDelete()) }
                val confirmDelete = compose.onNodeWithTag(confirmDeleteTag).assertIsDisplayed().assertIsEnabled()
                assertEquals(independent, fixture.catalog().collection(smart.id))
                assertEquals(dirty, fixture.native())
                confirmDelete.performTouchInput { click(center) }
                awaitText("Smart collection deleted.")
                list.performScrollToKey(Tags.FILTER)
                compose.onNodeWithTag(Tags.FILTER).assertTextEquals("All photos")
                val final = fixture.catalog()
                assertNull(final.collection(smart.id))
                assertEquals(RegularCatalog.Update.Rejected(RegularCatalog.Rejection.ID_COLLISION),
                    final.createSmartCollection(smart.id, "Reused ID", requireNotNull(independent.rule)))
                assertEquals(setOf(otherId), final.collection(manualId)?.itemIds)
                assertEquals(changed, final.item(originalId))
                assertEquals(otherItem, final.item(otherId))
                assertEquals(dirty, fixture.native())
                assertArrayEquals(originalBytes, fixture.read(originalUri))
                assertArrayEquals(otherBytes, fixture.read(otherUri))
            }
        }
    }

    @Test fun smartCollectionPersistsLiteralNameOrTagSearchAlongsideMetadataCriteria() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val ids = List(7) { UUID.randomUUID() }
            val matches = RegularCatalog.Metadata("Night Market", rating = 4, flag = RegularCatalog.Flag.PICKED,
                tags = setOf("city", "street"), favorite = true)
            val metadata = listOf(
                matches,
                matches.copy(name = "Lantern Pier", rating = 5, tags = setOf("city", "night-shift")),
                matches.copy(name = "Night Library", tags = setOf("rural"), description = "Leica restoration archive"),
                matches.copy(name = "Day Display"),
                matches.copy(name = "Night Depot", rating = 3),
                matches.copy(name = "Night Trail", flag = RegularCatalog.Flag.REJECTED),
                matches.copy(name = "Night Shore", favorite = false)
            )
            val profile = PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3)
            val bytes = ids.indices.map { index ->
                if (index == 3) independentlyPackedDisplayP3Png16(profile) else png(8, 24 + 12 * index)
            }
            val uris = bytes.map(fixture::createMedia)
            val assets = bytes.zip(uris).mapIndexed { index, (original, uri) ->
                RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(original), original.size.toLong(),
                    png16DisplayP3 = if (index == 3) RegularCatalog.Png16DisplayP3(3, 2) else null)
            }
            fun accept(result: RegularCatalog.Update) = (result as RegularCatalog.Update.Accepted).catalog
            fixture.changeCatalog { initial ->
                var catalog = initial
                for (index in ids.indices) {
                    catalog = accept(catalog.importOriginal(assets[index], ids[index], UUID.randomUUID(), metadata[index].name))
                    catalog = accept(catalog.updateItem(ids[index], 1, metadata[index]))
                }
                RegularCatalog.Update.Accepted(catalog)
            }

            fun wire(catalog: RegularCatalog): ByteArray = ByteArrayOutputStream().also {
                RegularCatalogCodec.write(catalog, it)
            }.toByteArray()
            fun version(payload: ByteArray): Int = DataInputStream(payload.inputStream()).use {
                it.readInt()
                it.readUnsignedShort()
            }
            fun showPhoto(id: UUID) {
                val tag = Tags.item(id)
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(tag)
                compose.onNodeWithTag(tag).assertIsDisplayed()
            }

            val before = fixture.catalog()
            val beforeItems = before.query()
            val initialWire = wire(before)
            assertEquals(11, version(initialWire))
            assertArrayEquals(initialWire, wire(RegularCatalogCodec.read(initialWire.inputStream()).catalog))
            val searchTag = "regular-catalog-smart-search"
            val matchingTag = "regular-catalog-smart-tags-match"
            lateinit var saved: RegularCatalog.Collection
            lateinit var dirty: NativeRegularState
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                select(ids[0])
                panelAction(Tags.OPEN_ORIGINAL)
                val opened = awaitNative(fixture) { it.uri == uris[0] }
                tap("Golden")
                dirty = awaitNative(fixture) { it.ownerId == opened.ownerId && it.document != opened.document }
                openCatalog()
                fun openTagFilter() {
                    compose.onNodeWithTag(Tags.LIST).performScrollToKey("metadata-filters")
                    panelAction("regular-catalog-metadata-filter")
                }
                fun chooseAbsentTags() {
                    compose.onNodeWithTag("regular-catalog-filter-tags").performScrollTo()
                        .performTextReplacement("forest\ncoast")
                    panelAction("regular-catalog-filter-tags-match")
                    compose.onNodeWithTag("regular-catalog-filter-tags-match-1").assertIsDisplayed().performClick()
                }
                openTagFilter()
                chooseAbsentTags()
                lateinit var heldApply: () -> Boolean
                compose.onNodeWithTag("regular-catalog-apply-filters").assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.OnClick) { heldApply = it }
                tap("Cancel")
                compose.runOnIdle { heldApply() }
                showPhoto(ids[0])
                openTagFilter()
                chooseAbsentTags()
                panelAction("regular-catalog-apply-filters")
                awaitText("No photos match these filters.")
                openTagFilter()
                panelAction("regular-catalog-reset-filters")
                showPhoto(ids[0])

                openTagFilter()
                compose.onNodeWithTag("regular-catalog-search").performScrollTo().performTextReplacement("restoration")
                panelAction("regular-catalog-apply-filters")
                awaitText("No photos match these filters.")
                openTagFilter()
                compose.onNodeWithTag("regular-catalog-search-metadata").performScrollTo().assertIsOff().performClick()
                panelAction("regular-catalog-apply-filters")
                showPhoto(ids[2])
                compose.onNodeWithTag(Tags.item(ids[0])).assertDoesNotExist()
                openTagFilter()
                panelAction("regular-catalog-reset-filters")
                showPhoto(ids[0])

                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.CREATE_SMART)
                panelAction(Tags.CREATE_SMART)
                compose.onNodeWithTag("regular-catalog-smart-name").performTextReplacement("City nights")
                compose.onNodeWithTag(searchTag).performScrollTo().performTextReplacement("  nIgHt  ")
                panelAction("regular-catalog-smart-minimum")
                compose.onNodeWithTag("regular-catalog-smart-minimum-4").assertIsDisplayed().performClick()
                panelAction("regular-catalog-smart-flag")
                compose.onNodeWithTag("regular-catalog-smart-flag-2").assertIsDisplayed().performClick()
                panelAction("regular-catalog-smart-favorites")
                compose.onNodeWithTag("regular-catalog-smart-tags").performScrollTo().performTextReplacement("CITY")
                panelAction("regular-catalog-smart-save")
                awaitText("Smart collection saved.")
                val catalog = fixture.catalog()
                saved = catalog.collections().single()
                assertEquals(RegularCatalog.SmartRule(4, RegularCatalog.Flag.PICKED, setOf("city"),
                    favoritesOnly = true, searchText = "nIgHt"), saved.rule)
                assertEquals(ids.take(2), catalog.query(RegularCatalog.Query(saved.id)).map { it.id })
                assertEquals(listOf(ids[0]), catalog.query(RegularCatalog.Query(saved.id, searchText = "market")).map { it.id })
                val bytesWithRule = wire(catalog)
                assertEquals(12, version(bytesWithRule))
                assertArrayEquals(bytesWithRule, wire(RegularCatalogCodec.read(bytesWithRule.inputStream()).catalog))
                assertEquals(assets[3], catalog.sourceAsset(assets[3].id))
                showPhoto(ids[0])
                showPhoto(ids[1])
                assertEquals(dirty, fixture.native())

                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.EDIT_SMART)
                panelAction(Tags.EDIT_SMART)
                compose.onNodeWithTag("regular-catalog-smart-tags").performScrollTo()
                    .performTextReplacement("CITY\nrural")
                panelAction(matchingTag)
                compose.onNodeWithTag("$matchingTag-1").assertIsDisplayed().performClick()
                panelAction("regular-catalog-smart-save")
                awaitText("Smart collection saved.")
                val either = fixture.catalog()
                val anyRule = requireNotNull(saved.rule).copy(
                    requiredTags = setOf("city", "rural"), matchAnyTag = true
                )
                val updated = requireNotNull(either.collection(saved.id))
                assertEquals(saved.version + 1, updated.version)
                assertEquals(anyRule, updated.rule)
                saved = updated
                val query = RegularCatalog.Query(saved.id, requiredTags = setOf("city", "rural"))
                assertEquals(ids.take(3), either.query(RegularCatalog.Query(saved.id)).map { it.id })
                assertTrue(either.query(query).isEmpty())
                assertEquals(ids.take(3), either.query(query.copy(matchAnyTag = true)).map { it.id })
                assertTrue(either.query(query.copy(requiredTags = setOf("forest", "coast"), matchAnyTag = true)).isEmpty())
                val anyWire = wire(either)
                assertEquals(17, version(anyWire))
                assertArrayEquals(anyWire, wire(RegularCatalogCodec.read(anyWire.inputStream()).catalog))
                showPhoto(ids[2])
                assertEquals(dirty, fixture.native())
            }

            ActivityScenario.launch(MainActivity::class.java).use { fresh ->
                mount(fresh, fixture, PickerResults())
                awaitText("Golden")
                assertEquals(dirty, fixture.native())
                openCatalog()
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.FILTER)
                panelAction(Tags.FILTER)
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.collection(saved.id))
                panelAction(Tags.collection(saved.id))
                showPhoto(ids[0])
                showPhoto(ids[1])
                showPhoto(ids[2])
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.EDIT_SMART)
                panelAction(Tags.EDIT_SMART)
                compose.onNodeWithTag(matchingTag).performScrollTo().assertTextContains("Match: Any tag")
                compose.onNodeWithTag(searchTag).performScrollTo().assertTextContains("nIgHt")
                    .performTextReplacement("Missing")
                tap("Cancel")
                assertEquals(saved, fixture.catalog().collection(saved.id))
                showPhoto(ids[0])
                showPhoto(ids[1])

                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.EDIT_SMART)
                panelAction(Tags.EDIT_SMART)
                compose.onNodeWithTag(searchTag).performScrollTo().performTextReplacement("pIeR")
                panelAction("regular-catalog-smart-save")
                awaitText("Smart collection saved.")
                val final = fixture.catalog()
                assertEquals(saved.version + 1, final.collection(saved.id)?.version)
                assertEquals(requireNotNull(saved.rule).copy(searchText = "pIeR"), final.collection(saved.id)?.rule)
                assertEquals(listOf(ids[1]), final.query(RegularCatalog.Query(saved.id)).map { it.id })
                showPhoto(ids[1])
                assertEquals(beforeItems, final.query())

                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.EDIT_SMART)
                panelAction(Tags.EDIT_SMART)
                compose.onNodeWithTag(searchTag).performScrollTo().performTextReplacement("ReStOrAtIoN")
                val metadataTag = "regular-catalog-smart-search-metadata"
                compose.onNodeWithTag(metadataTag).performScrollTo().assertIsOff().performClick()
                panelAction("regular-catalog-smart-save")
                awaitText("Smart collection saved.")
                val withMetadata = fixture.catalog()
                val exact = requireNotNull(withMetadata.collection(saved.id))
                assertEquals(requireNotNull(saved.rule).copy(searchText = "ReStOrAtIoN", searchMetadata = true), exact.rule)
                assertEquals(listOf(ids[2]), withMetadata.query(RegularCatalog.Query(saved.id)).map { it.id })
                assertEquals(beforeItems, withMetadata.query())
                val metadataWire = wire(withMetadata)
                assertEquals(18, version(metadataWire))
                val reopened = RegularCatalogCodec.read(metadataWire.inputStream()).catalog
                assertEquals(exact, reopened.collection(saved.id))
                assertArrayEquals(metadataWire, wire(reopened))
                showPhoto(ids[2])
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.EDIT_SMART)
                panelAction(Tags.EDIT_SMART)
                compose.onNodeWithTag(metadataTag).performScrollTo().assertIsOn()
                tap("Cancel")
                assertEquals(dirty, fixture.native())
                for ((index, uri) in uris.withIndex()) {
                    assertArrayEquals(bytes[index], fixture.read(uri))
                    assertEquals(assets[index], final.sourceAsset(assets[index].id))
                }
            }
        }
    }

    @Test fun canonicalCatalogSearchKeepsLiveAndNamedResultsAndExactCopyCustody() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val ids = List(3) { UUID.randomUUID() }
            val bytes = ids.indices.map { index -> png(8, 24 + 12 * index) }
            val uris = bytes.map(fixture::createMedia)
            val assets = bytes.zip(uris).map { (original, uri) ->
                RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(original), original.size.toLong())
            }
            val decomposed = "CAFE\u0301"
            val composed = "CAFÉ"
            val metadata = listOf(
                RegularCatalog.Metadata("Cafe\u0301 at night"),
                RegularCatalog.Metadata("Lantern pier", tags = setOf("café")),
                RegularCatalog.Metadata("Cafe without the accent")
            )
            val copyId = UUID.randomUUID()
            fun accept(update: RegularCatalog.Update) = (update as RegularCatalog.Update.Accepted).catalog
            fixture.changeCatalog { initial ->
                var catalog = initial
                for (index in ids.indices) {
                    catalog = accept(catalog.importOriginal(assets[index], ids[index], UUID.randomUUID(), metadata[index].name))
                    catalog = accept(catalog.updateItem(ids[index], 1, metadata[index]))
                }
                val original = requireNotNull(catalog.item(ids[0]))
                catalog = accept(catalog.virtualCopy(original.id, original.version, copyId, UUID.randomUUID(),
                    "Print proof", EditDocument(grade = Grade(exposure = .2f))))
                val copy = requireNotNull(catalog.item(copyId))
                catalog.updateItem(copyId, copy.version, copy.metadata.copy(description = "Retained café print notes"))
            }
            val baseline = fixture.catalog()
            val original = requireNotNull(baseline.item(ids[0]))
            val copy = requireNotNull(baseline.item(copyId))
            assertEquals(RegularCatalog.ItemOrigin.VirtualCopy(original.id), copy.origin)
            assertEquals(original.sourceAssetId, copy.sourceAssetId)
            assertNotEquals(original.head.id, copy.head.id)
            assertNotEquals(original.head.recipe, copy.head.recipe)

            fun showPhoto(id: UUID) {
                val tag = Tags.item(id)
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(tag)
                compose.onNodeWithTag(tag).assertIsDisplayed()
            }
            fun openFilter() {
                compose.onNodeWithTag(Tags.LIST).performScrollToKey("metadata-filters")
                panelAction("regular-catalog-metadata-filter")
            }
            fun matched(catalog: RegularCatalog, query: RegularCatalog.Query) =
                catalog.query(query).map(RegularCatalog.Item::id)

            val live = RegularCatalog.Query(searchText = composed)
            lateinit var saved: RegularCatalog.Collection
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                openFilter()
                compose.onNodeWithTag("regular-catalog-search").performScrollTo().performTextReplacement(composed)
                panelAction("regular-catalog-apply-filters")
                showPhoto(ids[0])
                showPhoto(ids[1])
                assertEquals(ids.take(2), matched(fixture.catalog(), live))
                assertEquals(listOf(ids[2]), matched(fixture.catalog(), live.copy(searchText = "CAFE")))
                openFilter()
                compose.onNodeWithTag("regular-catalog-search-metadata").performScrollTo().assertIsOff().performClick()
                panelAction("regular-catalog-apply-filters")
                showPhoto(copyId)
                assertEquals(ids.take(2) + copyId, matched(fixture.catalog(), live.copy(searchMetadata = true)))
                openFilter()
                panelAction("regular-catalog-reset-filters")
                showPhoto(ids[2])

                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.CREATE_SMART)
                panelAction(Tags.CREATE_SMART)
                compose.onNodeWithTag("regular-catalog-smart-name").performTextReplacement("Accented cafe search")
                compose.onNodeWithTag("regular-catalog-smart-search").performScrollTo().performTextReplacement(decomposed)
                compose.onNodeWithTag("regular-catalog-smart-search-metadata").performScrollTo().assertIsOff().performClick()
                panelAction("regular-catalog-smart-save")
                awaitText("Smart collection saved.")
                val updated = fixture.catalog()
                saved = updated.collections().single()
                assertEquals(RegularCatalog.SmartRule(searchText = decomposed, searchMetadata = true), saved.rule)
                assertEquals(ids.take(2) + copyId, matched(updated, RegularCatalog.Query(saved.id)))
                assertEquals(baseline.query(), updated.query())
                showPhoto(copyId)
            }

            ActivityScenario.launch(MainActivity::class.java).use { fresh ->
                mount(fresh, fixture, PickerResults())
                openCatalog()
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.FILTER)
                panelAction(Tags.FILTER)
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.collection(saved.id))
                panelAction(Tags.collection(saved.id))
                showPhoto(ids[0])
                showPhoto(ids[1])
                showPhoto(copyId)
                val restored = fixture.catalog()
                assertEquals(saved, restored.collection(saved.id))
                assertEquals(ids.take(2) + copyId, matched(restored, RegularCatalog.Query(saved.id)))
                assertEquals(baseline.query(), restored.query())
                for (index in ids.indices) {
                    assertEquals(assets[index], restored.sourceAsset(assets[index].id))
                    assertArrayEquals(bytes[index], fixture.read(uris[index]))
                }
            }
        }
    }

    @Test fun favoriteSurvivesColdCatalogReopenWithoutChangingItsCopyFlagOrWorkingPhoto() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val bytes = png(8, 46)
            val source = fixture.createMedia(bytes)
            val asset = RegularCatalog.SourceAsset(UUID.randomUUID(), source.toString(), sha256(bytes), bytes.size.toLong())
            val originalId = UUID.randomUUID()
            val copyId = UUID.randomUUID()
            fun accepted(update: RegularCatalog.Update) = (update as RegularCatalog.Update.Accepted).catalog
            fixture.changeCatalog { start ->
                val catalog = accepted(start.importOriginal(asset, originalId, UUID.randomUUID(), "Harbor"))
                val picked = accepted(catalog.updateItem(originalId, 1,
                    RegularCatalog.Metadata("Harbor", 4, RegularCatalog.Flag.PICKED, setOf("city"))))
                val parent = requireNotNull(picked.item(originalId))
                picked.virtualCopy(originalId, parent.version, copyId, UUID.randomUUID(), "Harbor copy")
            }
            val original = requireNotNull(fixture.catalog().item(originalId))
            val copy = requireNotNull(fixture.catalog().item(copyId))
            lateinit var dirty: NativeRegularState
            lateinit var favorite: RegularCatalog.Item
            lateinit var smart: RegularCatalog.Collection

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                select(originalId)
                panelAction(Tags.OPEN_ORIGINAL)
                val opened = awaitNative(fixture) { it.uri == source }
                tap("Golden")
                dirty = awaitNative(fixture) { it.ownerId == opened.ownerId && it.document != opened.document }

                openCatalog()
                select(originalId)
                panelAction("regular-catalog-edit-details")
                val check = compose.onNodeWithTag("regular-catalog-favorite").performScrollTo()
                    .assertIsDisplayed().assertIsOff()
                check.performTouchInput { click(center) }
                check.assertIsOn()
                panelAction("regular-catalog-save-details")
                awaitText("Photo details saved.")
                favorite = requireNotNull(fixture.catalog().item(originalId))
                assertEquals(original.metadata.copy(favorite = true), favorite.metadata)
                assertEquals(original.version + 1, favorite.version)
                assertEquals(original.head, favorite.head)
                assertEquals(copy, fixture.catalog().item(copyId))

                compose.onNodeWithTag(Tags.LIST).performScrollToKey("metadata-filters")
                panelAction("regular-catalog-metadata-filter")
                compose.onNodeWithTag("regular-catalog-filter-favorites").performScrollTo().assertIsOff().performClick()
                panelAction("regular-catalog-apply-filters")
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(originalId))
                compose.onNodeWithTag(Tags.item(originalId)).assertIsDisplayed()
                compose.onNodeWithTag(Tags.item(copyId)).assertDoesNotExist()
                assertEquals(listOf(favorite), fixture.catalog().query(RegularCatalog.Query(favoritesOnly = true)))
                assertEquals(dirty, fixture.native())

                compose.onNodeWithTag(Tags.LIST).performScrollToKey("metadata-filters")
                panelAction("regular-catalog-metadata-filter")
                panelAction("regular-catalog-reset-filters")
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.CREATE_SMART)
                panelAction(Tags.CREATE_SMART)
                compose.onNodeWithTag("regular-catalog-smart-name").performTextReplacement("Favorite harbor")
                compose.onNodeWithTag("regular-catalog-smart-favorites").performScrollTo().assertIsOff().performClick()
                panelAction("regular-catalog-smart-save")
                awaitText("Smart collection saved.")
                smart = fixture.catalog().collections().single()
                assertEquals(RegularCatalog.SmartRule(favoritesOnly = true), smart.rule)
                assertEquals(listOf(favorite), fixture.catalog().query(RegularCatalog.Query(smart.id)))
            }

            ActivityScenario.launch(MainActivity::class.java).use { fresh ->
                mount(fresh, fixture, PickerResults())
                awaitText("Golden")
                assertEquals(dirty, fixture.native())
                openCatalog()
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.FILTER)
                panelAction(Tags.FILTER)
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.collection(smart.id))
                panelAction(Tags.collection(smart.id))
                select(originalId)
                assertEquals(smart, fixture.catalog().collection(smart.id))
                assertEquals(favorite, fixture.catalog().item(originalId))
                assertEquals(copy, fixture.catalog().item(copyId))
                panelAction("regular-catalog-edit-details")
                compose.onNodeWithTag("regular-catalog-favorite").performScrollTo().assertIsOn().performClick()
                fixture.changeCatalog { catalog ->
                    catalog.updateItem(originalId, favorite.version, favorite.metadata.copy(rating = 5))
                }
                panelAction("regular-catalog-save-details")
                awaitText("The catalog changed. Check the refreshed entries before trying again.")
                val current = requireNotNull(fixture.catalog().item(originalId))
                assertEquals(favorite.metadata.copy(rating = 5), current.metadata)
                assertEquals(favorite.head, current.head)

                select(originalId)
                panelAction("regular-catalog-edit-details")
                compose.onNodeWithTag("regular-catalog-favorite").performScrollTo().assertIsOn().performClick()
                panelAction("regular-catalog-save-details")
                awaitText("Photo details saved.")
                assertTrue(fixture.catalog().query(RegularCatalog.Query(smart.id)).isEmpty())
                awaitText("No photos in this collection.")
                assertEquals(current.metadata.copy(favorite = false), fixture.catalog().item(originalId)?.metadata)
                assertEquals(copy, fixture.catalog().item(copyId))
                assertEquals(asset, fixture.catalog().sourceAsset(asset.id))
                assertEquals(dirty, fixture.native())
                assertArrayEquals(bytes, fixture.read(source))
            }
        }
    }

    @Test fun actualCatalogColorLabelAppliesIndependentlyAndSurvivesColdSavedFilterAndXmp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val bytes = png(8, 62)
            val source = fixture.createMedia(bytes)
            val sidecarNamespace = "http://ns.adobe.com/photoshop/1.0/"
            val incoming = """
                <a:xmpmeta xmlns:a="adobe:ns:meta/">
                  <r:RDF xmlns:r="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                    <r:Description r:about="" xmlns:p="$sidecarNamespace"
                        xmlns:b="http://ns.adobe.com/xap/1.0/" p:LabelColor="Purple" b:Label="Red"/>
                  </r:RDF>
                </a:xmpmeta>
            """.trimIndent().toByteArray(Charsets.UTF_8)
            val sidecar = fixture.createMedia(incoming)
            val output = fixture.createMedia(byteArrayOf())
            val asset = RegularCatalog.SourceAsset(UUID.randomUUID(), source.toString(), sha256(bytes), bytes.size.toLong())
            val originalId = UUID.randomUUID()
            val copyId = UUID.randomUUID()
            fun accepted(update: RegularCatalog.Update) = (update as RegularCatalog.Update.Accepted).catalog
            fixture.changeCatalog { start ->
                val original = accepted(start.importOriginal(asset, originalId, UUID.randomUUID(), "Pier"))
                val catalog = accepted(original.updateItem(originalId, 1,
                    RegularCatalog.Metadata("Pier", 4, RegularCatalog.Flag.PICKED, setOf("sea"), favorite = true)))
                val item = requireNotNull(catalog.item(originalId))
                catalog.virtualCopy(item.id, item.version, copyId, UUID.randomUUID(), "Pier copy")
            }
            val original = requireNotNull(fixture.catalog().item(originalId))
            val copy = requireNotNull(fixture.catalog().item(copyId))
            lateinit var dirty: NativeRegularState
            lateinit var labeledCopy: RegularCatalog.Item
            lateinit var smart: RegularCatalog.Collection
            val blue = RegularCatalog.ColorLabel.BLUE
            val purple = RegularCatalog.ColorLabel.PURPLE
            val picker = PickerResults(expectedXmpName = "Pier.xmp")

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, picker)
                openCatalog()
                select(originalId)
                panelAction(Tags.OPEN_ORIGINAL)
                val opened = awaitNative(fixture) { it.uri == source }
                tap("Golden")
                dirty = awaitNative(fixture) { it.ownerId == opened.ownerId && it.document != opened.document }
                openCatalog()
                select(copyId)
                panelAction("regular-catalog-edit-details")
                panelAction("regular-catalog-item-color")
                panelAction("regular-catalog-item-color-4")
                compose.onNodeWithText("Color label: Blue").assertIsDisplayed()
                tap("Cancel")
                assertEquals(copy, fixture.catalog().item(copyId))

                panelAction("regular-catalog-edit-details")
                panelAction("regular-catalog-item-color")
                panelAction("regular-catalog-item-color-4")
                panelAction("regular-catalog-save-details")
                awaitText("Photo details saved.")
                labeledCopy = requireNotNull(fixture.catalog().item(copyId))
                assertEquals(copy.copy(version = copy.version + 1, metadata = copy.metadata.copy(colorLabel = blue)), labeledCopy)
                assertEquals(original, fixture.catalog().item(originalId))

                compose.onNodeWithTag(Tags.LIST).performScrollToKey("metadata-filters")
                panelAction("regular-catalog-metadata-filter")
                panelAction("regular-catalog-filter-color")
                panelAction("regular-catalog-filter-color-4")
                panelAction("regular-catalog-apply-filters")
                select(copyId)
                compose.onNodeWithTag(Tags.item(originalId)).assertDoesNotExist()
                assertEquals(listOf(labeledCopy), fixture.catalog().query(RegularCatalog.Query(colorLabel = blue)))
                compose.onNodeWithTag(Tags.LIST).performScrollToKey("metadata-filters")
                panelAction("regular-catalog-metadata-filter")
                panelAction("regular-catalog-reset-filters")

                select(originalId)
                panelAction(Tags.XMP_SIDECAR)
                panelAction(CatalogXmpTags.IMPORT)
                deliver(picker, ActivityResultContracts.OpenDocument::class.java, sidecar)
                awaitText("Color label · Purple")
                assertEquals(original, fixture.catalog().item(originalId))
                panelAction(CatalogXmpTags.APPLY)
                awaitText("XMP metadata imported.")
                assertEquals(original.copy(version = original.version + 1, metadata = original.metadata.copy(colorLabel = purple)),
                    fixture.catalog().item(originalId))
                assertEquals(labeledCopy, fixture.catalog().item(copyId))

                select(originalId)
                panelAction(Tags.XMP_SIDECAR)
                panelAction(CatalogXmpTags.EXPORT)
                deliver(picker, ActivityResultContracts.CreateDocument::class.java, output)
                awaitText("XMP sidecar verified.")
                val parsed = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
                    .newDocumentBuilder().parse(fixture.read(output).inputStream())
                val labels = parsed.getElementsByTagNameNS(sidecarNamespace, "LabelColor")
                assertEquals(1, labels.length)
                assertEquals("purple", labels.item(0).textContent)
                panelAction(CatalogXmpTags.CANCEL)

                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.CREATE_SMART)
                panelAction(Tags.CREATE_SMART)
                compose.onNodeWithTag("regular-catalog-smart-name").performTextReplacement("Purple pier")
                panelAction("regular-catalog-smart-color")
                panelAction("regular-catalog-smart-color-5")
                panelAction("regular-catalog-smart-save")
                awaitText("Smart collection saved.")
                smart = fixture.catalog().collections().single()
                assertEquals(RegularCatalog.SmartRule(colorLabel = purple), smart.rule)
                assertEquals(dirty, fixture.native())
            }

            ActivityScenario.launch(MainActivity::class.java).use { fresh ->
                mount(fresh, fixture, PickerResults())
                awaitText("Golden")
                assertEquals(dirty, fixture.native())
                openCatalog()
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.FILTER)
                panelAction(Tags.FILTER)
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.collection(smart.id))
                panelAction(Tags.collection(smart.id))
                select(originalId)
                compose.onNodeWithTag(Tags.item(copyId)).assertDoesNotExist()
                assertEquals(listOf(originalId), fixture.catalog().query(RegularCatalog.Query(collectionId = smart.id)).map { it.id })
                assertEquals(smart, fixture.catalog().collection(smart.id))
                assertEquals(labeledCopy, fixture.catalog().item(copyId))
                assertEquals(asset, fixture.catalog().sourceAsset(asset.id))
                assertEquals(dirty, fixture.native())
                assertArrayEquals(bytes, fixture.read(source))
                assertArrayEquals(incoming, fixture.read(sidecar))
            }
        }
    }

    @Test fun catalogSyncAppliesOnlyChosenAdjustmentsAndRejectsAStaleTargetAtomically() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val media = listOf(21, 47, 68, 95).map { png(8, it) }
            val uris = media.map(fixture::createMedia)
            val ids = List(4) { UUID.randomUUID() }
            val assets = media.zip(uris).map { (bytes, uri) ->
                RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(bytes), bytes.size.toLong())
            }
            val sourceGrade = Grade(exposure = .42f, contrast = .23f, fade = .14f, saturation = .35f,
                temperature = .27f, sharpen = .2f, vignette = .2f,
                redCurve = CurvePoints().change(1, .35f), masterCurve = CurvePoints().change(2, .63f))
            val sourceGeometry = EditDocument(grade = sourceGrade, mirrored = true,
                crop = CropRatio.FREE, cropFrame = CropFrame(.16f, .08f, .84f, .92f),
                masks = listOf(LocalMask(centerX = .34f, exposure = .24f)))
            val source = sourceGeometry.copy(privacy = listOf(PrivacyEdit(PrivacyKind.PIXELATE, centerX = .3f,
                authoringGeometry = PhotoGeometry.from(sourceGeometry))))

            fun target(shift: Float, turns: Int, text: String): EditDocument {
                val geometry = EditDocument(
                    grade = Grade(exposure = -.22f, saturation = shift, temperature = -.2f, sharpen = .12f),
                    quarterTurns = turns, crop = CropRatio.FREE, cropFrame = CropFrame(.1f, .1f, .9f, .85f),
                    masks = listOf(LocalMask(centerX = .36f + shift, centerY = .67f, exposure = -.15f)),
                    creative = CreativeDocument(text = listOf(TextOverlay(content = text)))
                )
                return geometry.copy(privacy = listOf(PrivacyEdit(PrivacyKind.BLACK_BAR, centerX = .59f,
                    authoringGeometry = PhotoGeometry.from(geometry))))
            }
            val documents = listOf(source, target(.1f, 1, "Keep left"), target(.2f, 2, "Keep right"), EditDocument())
            val keys = listOf("Sync source", "First selected target", "Second selected target", "Unchecked target")
            fun accept(update: RegularCatalog.Update) = (update as RegularCatalog.Update.Accepted).catalog
            fixture.changeCatalog { initial ->
                var current = initial
                for (index in ids.indices) {
                    current = accept(current.importOriginal(assets[index], ids[index], UUID.randomUUID(),
                        keys[index], documents[index]))
                }
                current.updateItem(ids[1], 1,
                    RegularCatalog.Metadata(keys[1], 3, RegularCatalog.Flag.PICKED, setOf("protected")))
            }
            val before = fixture.catalog().query().associateBy { it.id }
            val keepEdits = "Save this photo project, discard the unsaved changes, or cancel."

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                select(ids[0])
                panelAction(Tags.OPEN_EDITS)
                val opened = awaitNative(fixture) { it.uri == uris[0] }
                assertEquals(source, opened.document)
                tap("Golden")
                val dirty = awaitNative(fixture) { it.ownerId == opened.ownerId && it.document != source }
                openCatalog()
                select(ids[0])

                fun chooseSync() {
                    panelAction(Tags.SYNC)
                    compose.onNodeWithTag(CatalogSyncTags.APPLY).assertIsNotEnabled()
                    fun toggle(key: String) {
                        compose.onNodeWithTag(CatalogSyncTags.LIST).performScrollToKey(key)
                        panelAction(key)
                    }
                    toggle(CatalogSyncTags.scope(RegularCatalogAdjustments.Scope.LIGHT))
                    toggle(CatalogSyncTags.scope(RegularCatalogAdjustments.Scope.CURVES))
                    toggle(CatalogSyncTags.item(ids[1]))
                    toggle(CatalogSyncTags.item(ids[2]))
                    compose.onNodeWithTag(CatalogSyncTags.APPLY).assertTextContains("Sync 2 photos")
                }

                chooseSync()
                val applySync = compose.onNodeWithTag(CatalogSyncTags.APPLY)
                val canceledApply = requireNotNull(applySync.assertIsEnabled().fetchSemanticsNode()
                    .config[SemanticsActions.OnClick].action)
                val cancelSync = compose.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))
                cancelSync.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                applySync.assertDoesNotExist()
                compose.onNodeWithTag(Tags.SYNC).performScrollTo().assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click(center) }
                val sourceEditsNote = hasText("Crop and Privacy stay with each photo. Edit them separately.", substring = false)
                compose.onNodeWithTag(CatalogSyncTags.LIST).performScrollToNode(sourceEditsNote)
                compose.onNode(sourceEditsNote and hasAnyAncestor(isDialog())).assertIsDisplayed()
                applySync.assertIsNotEnabled()
                compose.runOnIdle { canceledApply() }
                applySync.assertIsNotEnabled()
                assertEquals(before, fixture.catalog().query().associateBy { it.id })
                assertEquals(dirty, fixture.native())
                cancelSync.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }

                chooseSync()
                val external = before.getValue(ids[2])
                fixture.changeCatalog {
                    it.updateItem(external.id, external.version, external.metadata.copy(name = "Independently renamed"))
                }
                panelAction(CatalogSyncTags.APPLY)
                awaitText("The catalog changed. Check the refreshed entries before trying again.")
                val refreshed = fixture.catalog().query().associateBy { it.id }
                assertEquals(before.getValue(ids[1]), refreshed.getValue(ids[1]))
                assertEquals(external.head, refreshed.getValue(ids[2]).head)
                assertEquals("Independently renamed", refreshed.getValue(ids[2]).metadata.name)
                assertEquals(dirty, fixture.native())

                select(ids[0])
                chooseSync()
                applySync.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                awaitText("Adjustments synced.")
                val after = fixture.catalog().query().associateBy { it.id }
                assertEquals(before.getValue(ids[0]), after.getValue(ids[0]))
                assertEquals(before.getValue(ids[3]), after.getValue(ids[3]))
                assertEquals(dirty, fixture.native())
                val expected = (1..2).associateWith { index ->
                    val oldItem = refreshed.getValue(ids[index])
                    val updated = after.getValue(ids[index])
                    val recipe = documents[index].copy(grade = documents[index].grade.copy(
                        exposure = .42f, contrast = .23f, fade = .14f,
                        redCurve = CurvePoints().change(1, .35f), masterCurve = CurvePoints().change(2, .63f)))
                    assertEquals(recipe, updated.head.document())
                    assertEquals(oldItem.metadata, updated.metadata)
                    assertEquals(oldItem.sourceAssetId, updated.sourceAssetId)
                    assertEquals(oldItem.origin, updated.origin)
                    assertEquals(oldItem.version + 1, updated.version)
                    assertEquals(listOf(oldItem.head), updated.undo)
                    assertTrue(updated.redo.isEmpty())
                    recipe
                }
                assertNotEquals(after.getValue(ids[1]).head.id, after.getValue(ids[2]).head.id)

                select(ids[1])
                panelAction(Tags.OPEN_EDITS)
                awaitText(keepEdits)
                compose.onNodeWithText("Discard", substring = true).assertIsEnabled().performClick()
                val adopted = awaitNative(fixture) { it.ownerId != dirty.ownerId && it.uri == uris[1] }
                assertEquals(expected.getValue(1), adopted.document)
                assertEquals(expected.getValue(1), adopted.clean)
                assertEquals("regular-catalog:" + assets[1].id, adopted.sourceId)
                for ((index, uri) in uris.withIndex()) assertArrayEquals(media[index], fixture.read(uri))
            }
        }
    }

    @Test fun catalogCopyPasteUsesFrozenAdjustmentsAndPreservesTheSelectedRecipient() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val originals = listOf(png(8, 21), png(8, 47), catalogSrgbPng16(31_000))
            val uris = originals.map(fixture::createMedia)
            val assets = originals.zip(uris).mapIndexed { index, (bytes, uri) ->
                RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(bytes), bytes.size.toLong(),
                    png16Srgb = RegularCatalog.Png16Srgb(3, 2).takeIf { index == 2 })
            }
            val ids = List(3) { UUID.randomUUID() }
            val names = listOf("Copy donor", "Paste recipient", "Native recipient")
            val donor = EditDocument(grade = Grade(exposure = -.55f, saturation = .36f),
                crop = CropRatio.FREE, cropFrame = CropFrame(.125f, .125f, .875f, .875f), mirrored = true)
            val recipientGeometry = EditDocument(grade = Grade(exposure = .4f, saturation = -.22f),
                crop = CropRatio.FREE, cropFrame = CropFrame(.19f, .09f, .91f, .86f),
                masks = listOf(LocalMask(centerX = .4f, exposure = -.15f)),
                creative = CreativeDocument(text = listOf(TextOverlay(content = "Keep recipient text"))))
            val recipient = recipientGeometry.copy(privacy = listOf(PrivacyEdit(PrivacyKind.BLACK_BAR, centerX = .59f,
                authoringGeometry = PhotoGeometry.from(recipientGeometry))))
            val recipes = listOf(donor, recipient, EditDocument())
            fixture.changeCatalog { initial ->
                var result: RegularCatalog.Update.Accepted = RegularCatalog.Update.Accepted(initial)
                for (index in ids.indices) {
                    result = result.catalog.importOriginal(assets[index], ids[index], UUID.randomUUID(),
                        names[index], recipes[index]) as RegularCatalog.Update.Accepted
                }
                result
            }
            val initial = fixture.catalog().query().associateBy { it.id }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                select(ids[0])
                panelAction(Tags.COPY_ADJUSTMENTS)
                awaitText("Copied adjustments from “Copy donor”.")
                assertEquals(initial, fixture.catalog().query().associateBy { it.id })

                panelAction(Tags.RENAME)
                compose.onNodeWithTag(Tags.NAME).performTextReplacement("Renamed donor")
                panelAction(Tags.SUBMIT_NAME)
                awaitText("Renamed donor")
                val renamedDonor = requireNotNull(fixture.catalog().item(ids[0]))
                assertNotEquals(initial.getValue(ids[0]).version, renamedDonor.version)
                assertEquals(donor, renamedDonor.head.document())

                fun cancelPaste() {
                    compose.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog()))
                        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                }
                fun chooseColor() {
                    panelAction(Tags.PASTE_ADJUSTMENTS)
                    compose.onNodeWithTag(CatalogPasteTags.APPLY).assertIsNotEnabled()
                    val color = CatalogPasteTags.scope(RegularCatalogAdjustments.Scope.COLOR)
                    compose.onNodeWithTag(CatalogPasteTags.LIST).performScrollToKey(color)
                    panelAction(color)
                }

                select(ids[2])
                panelAction(Tags.PASTE_ADJUSTMENTS)
                awaitText("This photo has an incompatible source type or working profile.")
                compose.onNodeWithTag(CatalogPasteTags.APPLY).assertIsNotEnabled()
                cancelPaste()
                assertEquals(initial[ids[2]], fixture.catalog().item(ids[2]))

                select(ids[1])
                chooseColor()
                val sourceEditsNote = hasText("Crop and Privacy stay with each photo. Edit them separately.", substring = false)
                compose.onNodeWithTag(CatalogPasteTags.LIST).performScrollToNode(sourceEditsNote)
                compose.onNode(sourceEditsNote and hasAnyAncestor(isDialog())).assertIsDisplayed()
                val retiredApply = requireNotNull(compose.onNodeWithTag(CatalogPasteTags.APPLY).assertIsEnabled()
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                cancelPaste()
                select(ids[0])
                compose.runOnIdle { retiredApply() }
                assertEquals(renamedDonor, fixture.catalog().item(ids[0]))
                assertEquals(initial[ids[1]], fixture.catalog().item(ids[1]))

                select(ids[1])
                chooseColor()
                compose.onNodeWithText("From “Copy donor” to “Paste recipient”.").assertIsDisplayed()
                panelAction(CatalogPasteTags.APPLY)
                awaitText("Adjustments pasted.")
                val expected = recipient.copy(grade = recipient.grade.copy(saturation = donor.grade.saturation))
                val updated = requireNotNull(fixture.catalog().item(ids[1]))
                assertEquals(expected, updated.head.document())
                assertEquals(listOf(initial.getValue(ids[1]).head), updated.undo)
                assertEquals(initial.getValue(ids[1]).metadata, updated.metadata)
                assertEquals(renamedDonor, fixture.catalog().item(ids[0]))
                assertEquals(initial[ids[2]], fixture.catalog().item(ids[2]))
                val finalCatalog = fixture.catalog()
                for (asset in assets) assertEquals(asset, finalCatalog.sourceAsset(asset.id))
                for (index in uris.indices) assertArrayEquals(originals[index], fixture.read(uris[index]))

                select(ids[1])
                panelAction(Tags.OPEN_EDITS)
                val reopened = awaitNative(fixture) { it.uri == uris[1] && it.document == expected }
                assertEquals(expected, reopened.clean)
            }
        }
    }

    @Test fun ordinaryCatalogCanSyncAndPasteOnlyDetailAdjustments() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val originals = listOf(21, 47, 68, 95).map { png(8, it) }
            val uris = originals.map(fixture::createMedia)
            val assets = originals.zip(uris).map { (bytes, uri) ->
                RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(bytes), bytes.size.toLong())
            }
            val ids = List(4) { UUID.randomUUID() }
            val names = listOf("Detail donor", "Sync recipient", "Paste recipient", "Unselected sibling")
            val donor = EditDocument(
                grade = Grade(exposure = .36f, saturation = -.23f, clarity = .31f, texture = -.24f,
                    sharpen = .57f, sharpenThreshold = .19f, denoise = .28f),
                crop = CropRatio.FREE, cropFrame = CropFrame(.125f, .125f, .875f, .875f),
                mirrored = true
            )
            val syncRecipient = EditDocument(
                grade = Grade(exposure = -.2f, saturation = .17f, sharpen = .13f, vignette = .21f),
                quarterTurns = 1, masks = listOf(LocalMask(centerX = .39f, exposure = -.16f))
            )
            val pasteRecipient = EditDocument(
                grade = Grade(exposure = .29f, saturation = -.11f, clarity = -.15f, denoise = .12f),
                creative = CreativeDocument(text = listOf(TextOverlay(content = "Keep this caption")))
            )
            val recipes = listOf(donor, syncRecipient, pasteRecipient, EditDocument())
            fixture.changeCatalog { initial ->
                var result: RegularCatalog.Update.Accepted = RegularCatalog.Update.Accepted(initial)
                for (index in ids.indices) {
                    result = result.catalog.importOriginal(assets[index], ids[index], UUID.randomUUID(),
                        names[index], recipes[index]) as RegularCatalog.Update.Accepted
                }
                result
            }
            val before = fixture.catalog().query().associateBy { it.id }

            fun withExpectedDetail(document: EditDocument) = document.copy(grade = document.grade.copy(
                clarity = .31f, texture = -.24f, sharpen = .57f, sharpenThreshold = .19f, denoise = .28f
            ))

            fun assertRecipient(index: Int, recipe: EditDocument) {
                val prior = before.getValue(ids[index])
                val latest = requireNotNull(fixture.catalog().item(ids[index]))
                assertEquals(recipe, latest.head.document())
                assertEquals(prior.version + 1, latest.version)
                assertEquals(prior.metadata, latest.metadata)
                assertEquals(prior.sourceAssetId, latest.sourceAssetId)
                assertEquals(prior.origin, latest.origin)
                assertEquals(listOf(prior.head), latest.undo)
                assertTrue(latest.redo.isEmpty())
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                select(ids[0])
                panelAction(Tags.SYNC)
                val syncDetail = CatalogSyncTags.scope(RegularCatalogAdjustments.Scope.DETAIL)
                compose.onNodeWithTag(CatalogSyncTags.LIST).performScrollToKey(syncDetail)
                compose.onNodeWithTag(syncDetail).assertIsOff()
                compose.onNodeWithTag(CatalogSyncTags.APPLY).assertIsNotEnabled()
                panelAction(syncDetail)
                val target = CatalogSyncTags.item(ids[1])
                compose.onNodeWithTag(CatalogSyncTags.LIST).performScrollToKey(target)
                panelAction(target)
                panelAction(CatalogSyncTags.APPLY)
                awaitText("Adjustments synced.")
                assertRecipient(1, withExpectedDetail(syncRecipient))
                assertEquals(before.getValue(ids[0]), fixture.catalog().item(ids[0]))
                assertEquals(before.getValue(ids[2]), fixture.catalog().item(ids[2]))

                select(ids[0])
                panelAction(Tags.COPY_ADJUSTMENTS)
                awaitText("Copied adjustments from “Detail donor”.")
                panelAction(Tags.RENAME)
                compose.onNodeWithTag(Tags.NAME).performTextReplacement("Renamed Detail donor")
                panelAction(Tags.SUBMIT_NAME)
                awaitText("Renamed Detail donor")
                val renamed = requireNotNull(fixture.catalog().item(ids[0]))
                assertEquals(donor, renamed.head.document())

                select(ids[2])
                panelAction(Tags.PASTE_ADJUSTMENTS)
                awaitText("From “Detail donor” to “Paste recipient”.")
                val pasteDetail = CatalogPasteTags.scope(RegularCatalogAdjustments.Scope.DETAIL)
                compose.onNodeWithTag(CatalogPasteTags.LIST).performScrollToKey(pasteDetail)
                compose.onNodeWithTag(pasteDetail).assertIsOff()
                compose.onNodeWithTag(CatalogPasteTags.APPLY).assertIsNotEnabled()
                panelAction(pasteDetail)
                panelAction(CatalogPasteTags.APPLY)
                awaitText("Adjustments pasted.")
                assertRecipient(2, withExpectedDetail(pasteRecipient))
                assertRecipient(1, withExpectedDetail(syncRecipient))
                assertEquals(renamed, fixture.catalog().item(ids[0]))
                assertEquals(before.getValue(ids[3]), fixture.catalog().item(ids[3]))
                for (index in uris.indices) {
                    assertEquals(assets[index], fixture.catalog().sourceAsset(assets[index].id))
                    assertArrayEquals(originals[index], fixture.read(uris[index]))
                }
            }
        }
    }

    @Test fun nativePng16CatalogSyncAppliesCompatibleDevelopGroupsAndRetainsOriginals() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val outputRoot = File(context.filesDir, "regular-hdr-v1")
        check(outputRoot.mkdirs() || outputRoot.isDirectory)
        val outputFolder = Files.createTempDirectory(outputRoot.toPath(), "catalog-sync-png16-").toFile()
        try {
            Fixture(context).use { fixture ->
                val profile = PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3)
                val bytes = listOf(catalogSrgbPng16(31_000), catalogSrgbPng16(39_000),
                    independentlyPackedDisplayP3Png16(profile), catalogSrgbPng16(42_000))
                val uris = bytes.map(fixture::createMedia)
                val assets = bytes.zip(uris).mapIndexed { index, (original, uri) ->
                    RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(original),
                        original.size.toLong(), png16Srgb = if (index == 2) null else RegularCatalog.Png16Srgb(3, 2),
                        png16DisplayP3 = if (index == 2) RegularCatalog.Png16DisplayP3(3, 2) else null)
                }
                val ids = List(assets.size) { UUID.randomUUID() }
                val names = listOf("Native sync source", "Native sRGB target", "Different source profile",
                    "Different working profile")
                val source = EditDocument(
                    grade = Grade(exposure = -1f),
                    precisionWhiteBalance = RegularWhiteBalanceEdits(warmth = .2f, tint = -.35f),
                    precisionTone = RegularPrecisionToneEdits(highlightsEv = .25f, shadowsEv = .5f),
                    precisionCurve = RegularPrecisionCurveEdits(midpoint = .6f),
                    precisionComponentCurves = RegularPrecisionChannelCurvesEdits(
                        red = RegularPrecisionCurveEdits(quarter = .3f)),
                    precisionSaturation = RegularPrecisionSaturationEdits(.35f),
                    precisionDetail = RegularDetailEdits(sharpen = .8f, luminanceNoise = .6f, colorNoise = .4f),
                    precisionColorMixer = RegularPrecisionColorMixerEdits().withBand(
                        ColorBand.ORANGE, ColorMix(hue = .15f, luminance = -.1f))
                )
                val target = EditDocument(
                    grade = Grade(exposure = .25f),
                    precisionTone = RegularPrecisionToneEdits(shadowsEv = -.25f)
                )
                val documents = listOf(source, target, EditDocument(), EditDocument(
                    precisionProfile = RegularProfileEdits(convertedTo = RegularWorkingProfile.DISPLAY_P3)))
                fixture.changeCatalog { initial ->
                    var catalog = initial
                    var result: RegularCatalog.Update = RegularCatalog.Update.Accepted(catalog)
                    for (index in ids.indices) {
                        result = catalog.importOriginal(assets[index], ids[index], UUID.randomUUID(),
                            names[index], documents[index])
                        catalog = (result as RegularCatalog.Update.Accepted).catalog
                    }
                    result
                }
                val before = fixture.catalog()
                val beforeItems = before.query().associateBy { it.id }
                val sourceAnchor = RegularCatalogAdjustments.Anchor.of(beforeItems.getValue(ids[0]))
                for (incompatible in ids.drop(2)) {
                    val mixed = listOf(ids[1], incompatible).map { id ->
                        RegularCatalogAdjustments.Destination(
                            RegularCatalogAdjustments.Anchor.of(beforeItems.getValue(id)), UUID.randomUUID())
                    }
                    assertEquals(RegularCatalog.Update.Rejected(RegularCatalog.Rejection.INVALID_RECIPE),
                        RegularCatalogAdjustments.sync(before, sourceAnchor, mixed,
                            setOf(RegularCatalogAdjustments.Scope.LIGHT)))
                }
                assertEquals(beforeItems, fixture.catalog().query().associateBy { it.id })

                fun chooseTarget(vararg groups: RegularCatalogAdjustments.Scope) {
                    select(ids[0])
                    panelAction(Tags.SYNC)
                    compose.onNodeWithTag(CatalogSyncTags.APPLY).assertIsNotEnabled()
                    fun reveal(key: String) = compose.onNodeWithTag(CatalogSyncTags.LIST).performScrollToKey(key)
                    val firstScope = CatalogSyncTags.scope(groups.first())
                    reveal(firstScope)
                    compose.waitUntil(15_000) {
                        compose.onAllNodes(hasTestTag(firstScope) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                    }
                    for (incompatible in ids.drop(2)) {
                        val tag = CatalogSyncTags.item(incompatible)
                        reveal(tag)
                        compose.onNodeWithTag(tag).assertIsDisplayed().assertIsNotEnabled()
                    }
                    val whiteBalance = CatalogSyncTags.scope(RegularCatalogAdjustments.Scope.WHITE_BALANCE)
                    reveal(whiteBalance)
                    compose.onNodeWithTag(whiteBalance).assertTextContains("White balance", substring = true).assertIsOff()
                    for (group in groups) {
                        val tag = CatalogSyncTags.scope(group)
                        reveal(tag)
                        panelAction(tag)
                    }
                    val tag = CatalogSyncTags.item(ids[1])
                    reveal(tag)
                    panelAction(tag)
                    compose.onNodeWithTag(CatalogSyncTags.APPLY).assertTextContains("Sync 1 photo")
                }

                val light = target.copy(grade = target.grade.copy(exposure = -1f), precisionTone = source.precisionTone)
                lateinit var firstHead: RegularCatalog.Revision
                ActivityScenario.launch(MainActivity::class.java).use { host ->
                    mount(host, fixture, PickerResults())
                    openCatalog()
                    chooseTarget(RegularCatalogAdjustments.Scope.LIGHT)
                    tap("Cancel")
                    assertEquals(beforeItems, fixture.catalog().query().associateBy { it.id })
                    chooseTarget(RegularCatalogAdjustments.Scope.LIGHT)
                    panelAction(CatalogSyncTags.APPLY)
                    awaitText("Adjustments synced.")
                    val changed = requireNotNull(fixture.catalog().item(ids[1]))
                    val baseline = beforeItems.getValue(ids[1])
                    assertEquals(light, changed.head.document())
                    assertEquals(baseline.sourceAssetId, changed.sourceAssetId)
                    assertEquals(baseline.metadata, changed.metadata)
                    assertEquals(listOf(baseline.head), changed.undo)
                    assertEquals(baseline.version + 1, changed.version)
                    firstHead = changed.head
                }

                val output = FileProvider.getUriForFile(context, context.packageName + ".hdrmerge",
                    File(outputFolder, "synced light.png").apply { writeBytes(byteArrayOf(27, 39, 51)) })
                val pickers = PickerResults(expectedPhotoExportTitle = "GZEditorPro_16bit.png")
                ActivityScenario.launch(MainActivity::class.java).use { host ->
                    mount(host, fixture, pickers)
                    openCatalog()
                    select(ids[1])
                    panelAction(Tags.OPEN_EDITS)
                    val opened = awaitNative(fixture) { it.uri == uris[1] && it.precision == assets[1].precisionIdentity() }
                    assertEquals(light, opened.document)
                    assertEquals(light, opened.clean)
                    assertEquals("regular-catalog:" + assets[1].id, opened.sourceId)
                    tap("Options")
                    panelAction("workspace-command-export")
                    deliver(pickers, ActivityResultContracts.StartActivityForResult::class.java, output)
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithText("Saved 3 × 2 · 16-bit PNG", substring = true)
                            .fetchSemanticsNodes().isNotEmpty() && fixture.pendingExport() == null
                    }
                    val samples = independentCatalogPng16Rows(fixture.read(output))
                    // Independent sRGB transfer, CIE Y shadow-band gain and -1 EV on the target's own RGB16 samples.
                    val expected = intArrayOf(28_982, 11_684, 36_746, 24_871, 12_041, 37_689)
                    expected.indices.forEach { channel ->
                        assertEquals(expected[channel].toDouble(), samples[0][channel].toDouble(), 1.0)
                    }

                    openCatalog()
                    chooseTarget(RegularCatalogAdjustments.Scope.COLOR, RegularCatalogAdjustments.Scope.CURVES)
                    panelAction(CatalogSyncTags.APPLY)
                    val full = light.copy(precisionCurve = source.precisionCurve,
                        precisionComponentCurves = source.precisionComponentCurves,
                        precisionSaturation = source.precisionSaturation, precisionColorMixer = source.precisionColorMixer)
                    compose.waitUntil(15_000) { fixture.catalog().item(ids[1])?.head?.document() == full }
                    val adjusted = requireNotNull(fixture.catalog().item(ids[1]))
                    val originalTarget = beforeItems.getValue(ids[1])
                    assertEquals(listOf(originalTarget.head, firstHead), adjusted.undo)
                    assertEquals(originalTarget.version + 2, adjusted.version)

                    chooseTarget(RegularCatalogAdjustments.Scope.DETAIL)
                    panelAction(CatalogSyncTags.APPLY)
                    val developed = full.copy(precisionDetail = source.precisionDetail)
                    compose.waitUntil(15_000) { fixture.catalog().item(ids[1])?.head?.document() == developed }
                    val detailed = requireNotNull(fixture.catalog().item(ids[1]))
                    assertEquals(listOf(originalTarget.head, firstHead, adjusted.head), detailed.undo)
                    assertEquals(originalTarget.version + 3, detailed.version)

                    chooseTarget(RegularCatalogAdjustments.Scope.WHITE_BALANCE)
                    panelAction(CatalogSyncTags.APPLY)
                    val balanced = developed.copy(precisionWhiteBalance = source.precisionWhiteBalance)
                    compose.waitUntil(15_000) { fixture.catalog().item(ids[1])?.head?.document() == balanced }
                    val final = fixture.catalog()
                    val saved = requireNotNull(final.item(ids[1]))
                    assertEquals(listOf(originalTarget.head, firstHead, adjusted.head, detailed.head), saved.undo)
                    assertEquals(originalTarget.version + 4, saved.version)
                    assertEquals(light, fixture.native()?.document)
                    select(ids[1])
                    panelAction(Tags.OPEN_EDITS)
                    val reopened = awaitNative(fixture) {
                        it.uri == uris[1] && it.document == balanced && it.clean == balanced
                    }
                    assertEquals(assets[1].precisionIdentity(), reopened.precision)
                    for (unchanged in ids.filter { it != ids[1] }) {
                        assertEquals(beforeItems.getValue(unchanged), final.item(unchanged))
                    }
                    for ((index, uri) in uris.withIndex()) {
                        assertArrayEquals(bytes[index], fixture.read(uri))
                        assertEquals(assets[index], final.sourceAsset(assets[index].id))
                    }
                }
            }
        } finally {
            outputFolder.deleteRecursively()
        }
    }

    @Test fun developLookLibraryKeepsLegacyScopesAndRoundTripsAuthoredWhiteBalance() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val storage = fixture.contextFor(context)
            val library = File(storage.filesDir, "regular-develop-looks.v1")
            val working = RegularWorkingProfile.SRGB
            val detail = RegularDetailEdits(sharpen = .45f)
            val whiteBalance = RegularWhiteBalanceEdits(warmth = .5f, tint = -.25f)
            val target = EditDocument(
                precisionWhiteBalance = RegularWhiteBalanceEdits(warmth = -.4f, tint = .35f))

            fun readLooks(version: Int): List<RegularDevelopLook> {
                DataInputStream(library.inputStream()).use {
                    assertEquals(0x475a444c, it.readInt())
                    assertEquals(version, it.readUnsignedShort())
                }
                return (runBlocking { RegularDevelopLooks.load(storage) } as RegularDevelopLooks.Result.Ready).looks
            }

            fun saveLook(name: String, document: EditDocument, version: Int) {
                val saved = runBlocking {
                    RegularDevelopLooks.save(storage, name, working, document) { true }
                } as RegularDevelopLooks.Result.Ready
                assertEquals(saved.looks, readLooks(version))
            }

            val legacyRecipe = EditDocument(grade = Grade(exposure = -.5f))
            saveLook("Legacy light", legacyRecipe, 1)
            saveLook("Legacy detail", legacyRecipe.copy(precisionDetail = detail), 2)
            saveLook("Authored white balance",
                legacyRecipe.copy(precisionDetail = detail, precisionWhiteBalance = whiteBalance), 3)

            val looks = readLooks(3).associateBy { it.name }
            val legacy = looks.getValue("Legacy light")
            val legacyDetail = looks.getValue("Legacy detail")
            val authored = looks.getValue("Authored white balance")
            val scope = RegularCatalogAdjustments.Scope.WHITE_BALANCE
            assertEquals(RegularCatalogAdjustments.lookScopes, legacy.scopes)
            assertEquals(RegularCatalogAdjustments.lookScopes + RegularCatalogAdjustments.Scope.DETAIL, legacyDetail.scopes)
            assertEquals(legacyDetail.scopes + scope, authored.scopes)
            assertEquals(target.copy(grade = legacyRecipe.grade), legacy.applyTo(target))
            assertEquals(target.copy(grade = legacyRecipe.grade, precisionDetail = detail), legacyDetail.applyTo(target))
            assertEquals(target, legacy.applyTo(target, setOf(scope)))
            assertEquals(target.copy(precisionWhiteBalance = whiteBalance), authored.applyTo(target, setOf(scope)))
            assertEquals(target.copy(grade = legacyRecipe.grade, precisionDetail = detail),
                authored.applyTo(target, authored.scopes.toSet() - scope))
            assertTrue(authored.matches(working, target))
            assertFalse(authored.matches(RegularWorkingProfile.DISPLAY_P3, target))
            assertFalse(authored.matches(working, target.copy(
                precisionProfile = RegularProfileEdits(convertedTo = RegularWorkingProfile.DISPLAY_P3))))

            val bytes = library.readBytes()
            val bodyWithOldVersion = bytes.copyOf(bytes.size - 32)
            bodyWithOldVersion[5] = 2
            library.writeBytes(bodyWithOldVersion + MessageDigest.getInstance("SHA-256").digest(bodyWithOldVersion))
            assertTrue(runBlocking { RegularDevelopLooks.load(storage) } is RegularDevelopLooks.Result.Refused)
        }
    }

    @Test fun bayerCatalogSyncKeepsExposureAndLeavesOtherDevelopSettingsOwnedByEachPhoto() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val providerRoot = File(context.filesDir, "regular-hdr-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val folder = Files.createTempDirectory(providerRoot.toPath(), "catalog-sync-bayer-").toFile()
        fun document(name: String, bytes: ByteArray): Uri {
            val file = File(folder, name).apply { writeBytes(bytes) }
            return FileProvider.getUriForFile(context, context.packageName + ".hdrmerge", file)
        }
        try {
            Fixture(context).use { fixture ->
                val bytes = listedPointBayerDngBytes()
                val originalUri = document("Sync Bayer original.dng", bytes)
                val output = document("sync-bayer-output.png", byteArrayOf(17, 26, 39))
                val toneOutput = document("sync-bayer-tone.png", byteArrayOf(3, 7, 11))
                val whiteOutput = document("sync-bayer-white.png", byteArrayOf(4, 9, 13))
                val developOutput = document("sync-bayer-develop.png", byteArrayOf(5, 8, 13))
                val importPickers = PickerResults(expectBayerDng = true)
                lateinit var original: RegularCatalog.Item
                ActivityScenario.launch(MainActivity::class.java).use { host ->
                    mount(host, fixture, importPickers)
                    openCatalog()
                    compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.IMPORT_DNG)
                    panelAction(Tags.IMPORT_DNG)
                    deliver(importPickers, ActivityResultContracts.OpenDocument::class.java, originalUri)
                    awaitText("Photo added to the catalog.")
                    original = fixture.catalog().query().single()
                }

                val before = requireNotNull(fixture.catalog().sourceAsset(original.sourceAssetId))
                assertEquals(RegularCatalog.BayerDng(3, 2), before.bayerDng)
                assertEquals(sha256(bytes), before.sha256)
                val tone = RegularPrecisionToneEdits(shadowsEv = .5f, contrast = .5f)
                val donorGrade = RegularPrecisionColorGradeEdits(midtones = RegularPrecisionGradeRgb(red = .2f))
                val donorWhite = RegularWhiteBalanceEdits(warmth = .75f, tint = -.4f)
                val edits = EditDocument(grade = Grade(exposure = -1f),
                    precisionWhiteBalance = donorWhite,
                    precisionTone = tone.copy(colorGrade = donorGrade))
                val sourceId = UUID.randomUUID()
                fixture.changeCatalog { catalog ->
                    catalog.virtualCopy(original.id, original.version, sourceId, UUID.randomUUID(), "Bayer source", edits)
                }
                val snapshot = fixture.catalog()
                val sourceItem = requireNotNull(snapshot.item(sourceId))
                val sourceAnchor = RegularCatalogAdjustments.Anchor.of(sourceItem)
                val target = RegularCatalogAdjustments.Destination(
                    RegularCatalogAdjustments.Anchor.of(original), UUID.randomUUID())
                val copied = requireNotNull(RegularCatalogAdjustments.copy(snapshot, sourceAnchor))
                val pasted = RegularCatalogAdjustments.paste(snapshot, copied, target,
                    setOf(RegularCatalogAdjustments.Scope.WHITE_BALANCE)) as RegularCatalog.Update.Accepted
                assertEquals(original.head.document().copy(precisionWhiteBalance = donorWhite),
                    pasted.catalog.item(original.id)?.head?.document())
                assertEquals(sourceItem, pasted.catalog.item(sourceId))
                assertEquals(original, fixture.catalog().item(original.id))

                val exportPickers = PickerResults(expectedPhotoExportTitle = "GZEditorPro_16bit.png")
                ActivityScenario.launch(MainActivity::class.java).use { host ->
                    mount(host, fixture, exportPickers)
                    openCatalog()
                    select(sourceId)
                    panelAction(Tags.SYNC)
                    val exposure = CatalogSyncTags.scope(RegularCatalogAdjustments.Scope.LIGHT)
                    val whiteScope = CatalogSyncTags.scope(RegularCatalogAdjustments.Scope.WHITE_BALANCE)
                    compose.onNodeWithTag(CatalogSyncTags.LIST).performScrollToKey(whiteScope)
                    compose.onNodeWithTag(whiteScope).assertIsOff()
                    compose.onNodeWithTag(CatalogSyncTags.LIST).performScrollToKey(exposure)
                    compose.onNodeWithTag(exposure).assertTextContains("Exposure")
                    panelAction(exposure)
                    val targetRow = CatalogSyncTags.item(original.id)
                    compose.onNodeWithTag(CatalogSyncTags.LIST).performScrollToKey(targetRow)
                    panelAction(targetRow)
                    panelAction(CatalogSyncTags.APPLY)
                    awaitText("Adjustments synced.")
                    val synced = requireNotNull(fixture.catalog().item(original.id))
                    val expected = original.head.document().copy(grade = Grade(exposure = -1f))
                    assertEquals(expected, synced.head.document())
                    assertEquals(listOf(original.head), synced.undo)
                    assertEquals(sourceItem, fixture.catalog().item(sourceId))
                    assertEquals(before, fixture.catalog().sourceAsset(original.sourceAssetId))

                    select(original.id)
                    panelAction(Tags.OPEN_EDITS)
                    val opened = awaitNative(fixture) { it.uri == originalUri && it.precision == before.precisionIdentity() }
                    assertEquals(expected, opened.document)
                    tap("Options")
                    panelAction("workspace-command-export")
                    deliver(exportPickers, ActivityResultContracts.StartActivityForResult::class.java, output)
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithText("Saved 3 × 2 · 16-bit PNG", substring = true)
                            .fetchSemanticsNodes().isNotEmpty() && fixture.pendingExport() == null
                    }
                    val pixel = independentCatalogPng16Rows(fixture.read(output))[1]
                    // Independently established repaired Bayer sample, captured color calibration and -1 EV.
                    intArrayOf(28_146, 30_581, 36_483).forEachIndexed { channel, sample ->
                        assertEquals(sample.toDouble(), pixel[channel + 3].toDouble(), 1.0)
                    }
                    assertArrayEquals(bytes, fixture.read(originalUri))

                    val donorBeforeTone = edits.copy(grade = Grade(exposure = .75f))
                    fixture.changeCatalog {
                        it.edit(sourceId, sourceItem.version, UUID.randomUUID(), donorBeforeTone)
                    }
                    val toneDonor = requireNotNull(fixture.catalog().item(sourceId))
                    assertEquals(donorBeforeTone, toneDonor.head.document())

                    openCatalog()
                    select(sourceId)
                    panelAction(Tags.SYNC)
                    val toneScope = CatalogSyncTags.scope(RegularCatalogAdjustments.Scope.RAW_TONE)
                    compose.onNodeWithTag(CatalogSyncTags.LIST).performScrollToKey(toneScope)
                    compose.onNodeWithTag(toneScope).assertTextContains("Tone", substring = true)
                    panelAction(toneScope)
                    compose.onNodeWithTag(CatalogSyncTags.LIST).performScrollToKey(targetRow)
                    panelAction(targetRow)
                    panelAction(CatalogSyncTags.APPLY)
                    awaitText("Adjustments synced.")
                    val toned = requireNotNull(fixture.catalog().item(original.id))
                    val expectedTone = expected.copy(precisionTone = tone)
                    assertEquals(expectedTone, toned.head.document())
                    assertEquals(listOf(original.head, synced.head), toned.undo)
                    assertEquals(toneDonor, fixture.catalog().item(sourceId))
                    assertEquals(before, fixture.catalog().sourceAsset(original.sourceAssetId))
                    assertEquals(expected, fixture.native()?.document)

                    select(original.id)
                    panelAction(Tags.OPEN_EDITS)
                    val reopened = awaitNative(fixture) { it.uri == originalUri && it.document == expectedTone }
                    assertEquals(before.precisionIdentity(), reopened.precision)
                    tap("Options")
                    panelAction("workspace-command-export")
                    deliver(exportPickers, ActivityResultContracts.StartActivityForResult::class.java, toneOutput)
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithText("Saved 3 × 2 · 16-bit PNG", substring = true)
                            .fetchSemanticsNodes().isNotEmpty() && fixture.pendingExport() == null
                    }
                    val tonedPixel = independentCatalogPng16Rows(fixture.read(toneOutput))[1]
                    // Independent linear luminance, middle-gray contrast and the already retained -1 EV.
                    intArrayOf(30_315, 32_916, 39_221).forEachIndexed { channel, sample ->
                        assertEquals(sample.toDouble(), tonedPixel[channel + 3].toDouble(), 3.0)
                    }
                    assertArrayEquals(bytes, fixture.read(originalUri))

                    val targetBeforeDevelop = expectedTone.copy(
                        precisionCurve = RegularPrecisionCurveEdits(midpoint = .6f),
                        precisionDetail = RegularDetailEdits(sharpen = .4f))
                    val saturation = RegularPrecisionSaturationEdits(amount = -1f)
                    val donorBeforeDevelop = donorBeforeTone.copy(
                        precisionTone = RegularPrecisionToneEdits(),
                        precisionSaturation = saturation)
                    fixture.changeCatalog {
                        it.edit(original.id, toned.version, UUID.randomUUID(), targetBeforeDevelop)
                    }
                    fixture.changeCatalog {
                        it.edit(sourceId, toneDonor.version, UUID.randomUUID(), donorBeforeDevelop)
                    }
                    val developTarget = requireNotNull(fixture.catalog().item(original.id))
                    val developDonor = requireNotNull(fixture.catalog().item(sourceId))
                    assertEquals(targetBeforeDevelop, developTarget.head.document())
                    assertEquals(donorBeforeDevelop, developDonor.head.document())

                    openCatalog()
                    select(sourceId)
                    panelAction(Tags.SYNC)
                    for (scope in listOf(RegularCatalogAdjustments.Scope.COLOR,
                        RegularCatalogAdjustments.Scope.CURVES, RegularCatalogAdjustments.Scope.DETAIL)) {
                        val row = CatalogSyncTags.scope(scope)
                        compose.onNodeWithTag(CatalogSyncTags.LIST).performScrollToKey(row)
                        compose.onNodeWithTag(row).assertTextContains(scope.label, substring = true)
                        panelAction(row)
                    }
                    compose.onNodeWithTag(CatalogSyncTags.LIST).performScrollToKey(targetRow)
                    panelAction(targetRow)
                    panelAction(CatalogSyncTags.APPLY)
                    awaitText("Adjustments synced.")
                    val developed = requireNotNull(fixture.catalog().item(original.id))
                    val expectedDevelop = expectedTone.copy(precisionSaturation = saturation)
                    assertEquals(expectedDevelop, developed.head.document())
                    assertEquals(developTarget.undo + developTarget.head, developed.undo)
                    assertEquals(developDonor, fixture.catalog().item(sourceId))
                    assertEquals(before, fixture.catalog().sourceAsset(original.sourceAssetId))
                    assertEquals(expectedTone, fixture.native()?.document)

                    select(original.id)
                    panelAction(Tags.OPEN_EDITS)
                    val afterDevelop = awaitNative(fixture) { it.uri == originalUri && it.document == expectedDevelop }
                    assertEquals(before.precisionIdentity(), afterDevelop.precision)
                    tap("Options")
                    panelAction("workspace-command-export")
                    deliver(exportPickers, ActivityResultContracts.StartActivityForResult::class.java, developOutput)
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithText("Saved 3 × 2 · 16-bit PNG", substring = true)
                            .fetchSemanticsNodes().isNotEmpty() && fixture.pendingExport() == null
                    }
                    val developedPixel = independentCatalogPng16Rows(fixture.read(developOutput))[1]
                    // Decode the independent tone witness to linear sRGB, apply luminance, then encode to 16-bit.
                    for (channel in 3..5) assertEquals(32_902.0, developedPixel[channel].toDouble(), 3.0)
                    assertArrayEquals(bytes, fixture.read(originalUri))

                    // Use the retained Exposure recipe to isolate the white-balance output reference.
                    fixture.changeCatalog {
                        it.edit(original.id, developed.version, UUID.randomUUID(), expected)
                    }
                    val whiteTarget = requireNotNull(fixture.catalog().item(original.id))

                    openCatalog()
                    select(sourceId)
                    panelAction(Tags.SYNC)
                    compose.onNodeWithTag(CatalogSyncTags.LIST).performScrollToKey(whiteScope)
                    compose.onNodeWithTag(whiteScope)
                        .assertTextContains("White balance · Relative warmth and tint", substring = true)
                        .assertIsOff()
                    panelAction(whiteScope)
                    compose.onNodeWithTag(CatalogSyncTags.LIST).performScrollToKey(targetRow)
                    panelAction(targetRow)
                    panelAction(CatalogSyncTags.APPLY)
                    awaitText("Adjustments synced.")

                    val balanced = requireNotNull(fixture.catalog().item(original.id))
                    val expectedWhite = expected.copy(precisionWhiteBalance = donorWhite)
                    assertEquals(expectedWhite, balanced.head.document())
                    assertEquals(whiteTarget.undo + whiteTarget.head, balanced.undo)
                    assertEquals(developDonor, fixture.catalog().item(sourceId))
                    assertEquals(before, fixture.catalog().sourceAsset(original.sourceAssetId))

                    select(original.id)
                    panelAction(Tags.OPEN_EDITS)
                    val afterWhite = awaitNative(fixture) { it.uri == originalUri && it.document == expectedWhite }
                    assertEquals(before.precisionIdentity(), afterWhite.precision)
                    tap("Options")
                    panelAction("workspace-command-export")
                    deliver(exportPickers, ActivityResultContracts.StartActivityForResult::class.java, whiteOutput)
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithText("Saved 3 × 2 · 16-bit PNG", substring = true)
                            .fetchSemanticsNodes().isNotEmpty() && fixture.pendingExport() == null
                    }
                    val balancedPixel = independentCatalogPng16Rows(fixture.read(whiteOutput))[1]
                    // Decode the -1 EV RGB reference, adapt D65 to (.3290, .3482), then encode RGB16.
                    intArrayOf(29_109, 30_587, 33_573).forEachIndexed { channel, sample ->
                        assertEquals(sample.toDouble(), balancedPixel[channel + 3].toDouble(), 3.0)
                    }
                    assertArrayEquals(bytes, fixture.read(originalUri))
                }
            }
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun typedCatalogPng16RetainsNativeEditsAndOriginalThroughNamedOpenAndColdRelink() {
        verifyTypedCatalogPrecision(bayerDng = false)
    }

    @Test fun namedCatalogPng16ReopensThroughTheVerifiedRelinkWithoutAnotherPicker() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val projectName = "Catalog PNG16 reconnect"
        val reconnectTitle = "Saved project needs its original photo"
        val useCatalogOriginal = "Use verified Catalog original"
        val staleMessage = "The saved project or Catalog original changed. Open the project again."
        val originalBytes = catalogSrgbPng16(32_768)
        val changedBytes = catalogSrgbPng16(33_000)
        val identity = RegularPrecisionSource.Identity(sha256(originalBytes), originalBytes.size.toLong(), 3, 2)
        val namedRecipe = EditDocument(grade = Grade(exposure = -1f))
        val replacementRecipe = EditDocument(grade = Grade(exposure = .5f))
        val originalName = "named-catalog-original.png"

        class PublicationHold {
            val reached = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
        }

        Fixture(context).use { fixture ->
            val storage = fixture.contextFor(context)
            val catalogStore = RegularCatalogStore(storage)
            val backupIo = RegularCatalogBackupIo(storage, 56L * 1024 * 1024)
            val nativeStore = NativeWorkStore(storage)
            val original = fixture.createPrecisionCatalogDocument(originalName, originalBytes)
            val firstAlias = fixture.createPrecisionCatalogDocument("first-exact-original.png", originalBytes)
            val secondAlias = fixture.createPrecisionCatalogDocument("second-exact-original.png", originalBytes)
            val receiver = fixture.createMedia(png(8, 56))
            val archive = fixture.createMedia(byteArrayOf())
            val pickers = PickerResults(allowCatalogBackup = true)
            val pendingHold = AtomicReference<PublicationHold?>(null)

            suspend fun readCatalog(): RegularCatalogStore.Snapshot = withTimeout(15_000L) {
                val result = catalogStore.load()
                checkNotNull((result as? RegularCatalogStore.Result.Ok)?.value) { "Catalog read failed: " + result }
            }

            fun assertCatalogUnchanged(expected: RegularCatalogStore.Snapshot) {
                val actual = runBlocking { readCatalog() }
                assertEquals(expected.identity, actual.identity)
                assertEquals(expected.catalog.dehydrate(), actual.catalog.dehydrate())
            }

            fun dialogText(label: String) = hasText(label, substring = false) and hasAnyAncestor(isDialog())

            fun clickDialog(label: String) {
                val enabled = dialogText(label) and isEnabled()
                compose.waitUntil(15_000) { compose.onAllNodes(enabled).fetchSemanticsNodes().size == 1 }
                val node = compose.onNode(enabled)
                if (!node.isDisplayed()) node.performScrollTo()
                node.assertIsDisplayed().assertIsEnabled().performClick()
            }

            fun openReconnect() {
                tap("Options")
                panelAction("workspace-command-open_project")
                awaitText("My editable projects")
                clickDialog(projectName)
                clickDialog("Open project")
                awaitText(reconnectTitle)
                val ready = dialogText(useCatalogOriginal) and isEnabled()
                compose.waitUntil(15_000) { compose.onAllNodes(ready).fetchSemanticsNodes().size == 1 }
                compose.onNode(ready).assertIsDisplayed()
                assertNull(pickers.pendingContract)
            }

            fun <T> changeBeforePublication(change: () -> T): T {
                val hold = PublicationHold()
                check(pendingHold.compareAndSet(null, hold))
                try {
                    clickDialog(useCatalogOriginal)
                    compose.waitUntil(15_000) { hold.reached.isCompleted }
                    return change()
                } finally {
                    pendingHold.compareAndSet(hold, null)
                    hold.release.complete(Unit)
                }
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, pickers) {
                    pendingHold.getAndSet(null)?.let {
                        it.reached.complete(Unit)
                        it.release.await()
                    }
                }

                openCatalog()
                panelAction(Tags.IMPORT)
                deliver(pickers, ActivityResultContracts.OpenDocument::class.java, original)
                awaitText("Photo added to the catalog.")
                val item = fixture.catalog().query().single()
                val asset = requireNotNull(fixture.catalog().sourceAsset(item.sourceAssetId))
                assertEquals(original.toString(), asset.uri)
                assertEquals(identity, asset.precisionIdentity())
                assertEquals(RegularPrecisionFormat.PNG16, asset.precisionFormat)
                select(item.id)
                panelAction(Tags.OPEN_EDITS)
                val opened = awaitNative(fixture) { it.uri == original && it.precision == identity }
                assertEquals("regular-catalog:" + asset.id, opened.sourceId)
                val exposure = compose.onNodeWithContentDescription("Adjust Exposure")
                compose.waitUntil(15_000) { exposure.isDisplayed() }
                exposure.performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(-1f)) }
                awaitNative(fixture) { it.ownerId == opened.ownerId && it.document == namedRecipe }
                tap("Options")
                panelAction("workspace-command-save")
                awaitText("Save editable project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(projectName)
                clickDialog("Save")
                awaitText("Project saved on your phone")
                val saved = requireNotNull(ProjectStore.loadNamed(storage, projectName))
                assertEquals(projectName, saved.project.name)
                assertEquals(original, saved.content.image)
                assertEquals(namedRecipe, saved.content.document)
                val manifest = requireNotNull(saved.content.linkedWork)

                tap("Options")
                tap("New Photo")
                deliver(pickers, ActivityResultContracts.PickVisualMedia::class.java, receiver)
                val prior = awaitNative(fixture) { it.uri == receiver && it.ownerId != opened.ownerId }
                val priorRef = requireNotNull(fixture.nativeRef())

                openCatalog()
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.BACKUP)
                panelAction(Tags.BACKUP)
                panelAction(CatalogBackupTags.WRITE)
                deliver(pickers, ActivityResultContracts.CreateDocument::class.java, archive)
                awaitText("Catalog backup verified.")
                val archived = fixture.catalog().dehydrate()
                assertEquals(archived, RegularCatalogCodec.read(fixture.read(archive).inputStream()).catalog.dehydrate())
                val parked = fixture.parkPrecisionCatalogDocument(originalName, "retained-original.png")
                panelAction(CatalogBackupTags.READ)
                deliver(pickers, ActivityResultContracts.OpenDocument::class.java, archive)
                awaitText("One original photo needs relinking.")
                val link = CatalogBackupTags.link(asset.id)
                compose.onNodeWithTag(CatalogBackupTags.LIST).performScrollToKey(link)
                panelAction(link)
                deliver(pickers, ActivityResultContracts.OpenDocument::class.java, firstAlias)
                awaitText("Original photo verified.")
                panelAction(CatalogBackupTags.RESTORE)
                awaitText("Catalog backup restored.")
                panelAction(CatalogBackupTags.CLOSE)
                panelAction(Tags.CLOSE)

                val repaired = runBlocking { readCatalog() }
                val firstAsset = asset.copy(uri = firstAlias.toString())
                assertEquals(archived.copy(sources = listOf(firstAsset)), repaired.catalog.dehydrate())
                assertEquals(item, repaired.catalog.item(item.id))
                assertEquals(prior, fixture.native())
                assertEquals(priorRef, fixture.nativeRef())
                assertNull(pickers.pendingContract)

                fun expectRefusal(message: String) {
                    awaitText(message)
                    compose.onNode(dialogText(message)).assertIsDisplayed()
                    assertEquals(prior, fixture.native())
                    assertEquals(priorRef, fixture.nativeRef())
                    assertNull(pickers.pendingContract)
                    clickDialog("Cancel")
                    compose.waitUntil(15_000) {
                        compose.onAllNodes(dialogText(reconnectTitle)).fetchSemanticsNodes().isEmpty()
                    }
                }

                openReconnect()
                fixture.replace(firstAlias, changedBytes)
                try {
                    clickDialog(useCatalogOriginal)
                    expectRefusal("The Catalog original could not be verified.")
                    assertCatalogUnchanged(repaired)
                    assertEquals(saved, ProjectStore.loadNamed(storage, projectName))
                    assertArrayEquals(changedBytes, fixture.read(firstAlias))
                } finally {
                    fixture.replace(firstAlias, originalBytes)
                }

                openReconnect()
                val relocated = changeBeforePublication {
                    assertEquals(saved, ProjectStore.loadNamed(storage, projectName))
                    runBlocking {
                        withTimeout(15_000L) {
                            val live = readCatalog()
                            assertEquals(repaired.identity, live.identity)
                            assertEquals(firstAsset, live.catalog.sourceAsset(asset.id))
                            val verified = backupIo.relink(
                                RegularCatalogBackupIo.Link(firstAsset, item.metadata.name, null), secondAlias
                            )
                            val location = requireNotNull(verified.uri).toString()
                            val moved = RegularCatalogBackup.merge(
                                live.catalog, live.catalog, mapOf(asset.id to location)
                            )
                            val result = catalogStore.commit(live.identity, moved)
                            checkNotNull((result as? RegularCatalogStore.Result.Ok)?.value) {
                                "Competing Catalog publication failed: " + result
                            }
                        }
                    }
                }
                assertNotEquals(repaired.identity, relocated.identity)
                val secondAsset = asset.copy(uri = secondAlias.toString())
                assertEquals(archived.copy(sources = listOf(secondAsset)), relocated.catalog.dehydrate())
                expectRefusal(staleMessage)
                assertCatalogUnchanged(relocated)
                assertEquals(saved, ProjectStore.loadNamed(storage, projectName))
                assertArrayEquals(originalBytes, fixture.read(firstAlias))

                openReconnect()
                val replacement = changeBeforePublication {
                    assertCatalogUnchanged(relocated)
                    runBlocking {
                        withTimeout(15_000L) {
                            val loaded = nativeStore.loadNamed(manifest, saved.project)
                            val state = checkNotNull((loaded as? NativeWorkResult.Ok)?.value) {
                                "Saved PNG16 work could not be loaded: " + loaded
                            }
                            val photo = requireNotNull(state.regular)
                            val changed = state.copy(regular = photo.copy(
                                document = replacementRecipe,
                                clean = replacementRecipe,
                                contentRevision = photo.contentRevision + 1
                            ))
                            val result = nativeStore.prepare(changed)
                            val staged = checkNotNull((result as? NativeWorkResult.Ok)?.value) {
                                "Competing named work could not be prepared: " + result
                            }
                            try {
                                val write = nativeStore.saveNamed(ProjectSaveIntent.Replace(saved.project), staged)
                                checkNotNull((write as? ProjectSaveResult.Saved)?.project) {
                                    "Competing named save failed: " + write
                                }
                            } finally {
                                nativeStore.release(staged)
                            }
                        }
                    }
                }
                assertEquals(saved.project.id, replacement.id)
                assertNotEquals(saved.project.version, replacement.version)
                val latest = requireNotNull(ProjectStore.loadNamed(storage, replacement))
                assertNotEquals(manifest, requireNotNull(latest.content.linkedWork))
                assertEquals(original, latest.content.image)
                assertEquals(replacementRecipe, latest.content.document)
                expectRefusal(staleMessage)
                assertCatalogUnchanged(relocated)
                assertEquals(latest, ProjectStore.loadNamed(storage, projectName))
                assertNull(ProjectStore.loadNamed(storage, saved.project))

                openReconnect()
                clickDialog(useCatalogOriginal)
                awaitText("Saved project opened with the verified Catalog original.")
                val reopened = awaitNative(fixture) {
                    it.ownerId != prior.ownerId && it.uri == secondAlias && it.savedRef == replacement
                }
                assertEquals(opened.sourceId, reopened.sourceId)
                assertEquals(RegularPrecisionFormat.PNG16, reopened.precisionFormat)
                assertEquals(identity, reopened.precision)
                assertEquals(replacementRecipe, reopened.document)
                assertEquals(replacementRecipe, reopened.clean)
                assertEquals(latest, ProjectStore.loadNamed(storage, projectName))
                assertCatalogUnchanged(relocated)
                assertNull(pickers.pendingContract)
                assertArrayEquals(originalBytes, fixture.read(parked))
                assertArrayEquals(originalBytes, fixture.read(firstAlias))
                assertArrayEquals(originalBytes, fixture.read(secondAlias))
            }
        }
    }

    @Test fun namedCatalogTiff16AndDngReopenThroughVerifiedRelinksWithoutAnotherPicker() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val namedRecipe = EditDocument(grade = Grade(exposure = -1f))
        val reconnectTitle = "Saved project needs its original photo"
        val useCatalogOriginal = "Use verified Catalog original"

        fun dialogText(label: String) = hasText(label, substring = false) and hasAnyAncestor(isDialog())

        fun clickDialog(label: String) {
            val enabled = dialogText(label) and isEnabled()
            compose.waitUntil(15_000) { compose.onAllNodes(enabled).fetchSemanticsNodes().size == 1 }
            val node = compose.onNode(enabled)
            if (!node.isDisplayed()) node.performScrollTo()
            node.assertIsDisplayed().assertIsEnabled().performClick()
        }

        for (format in listOf(RegularPrecisionFormat.TIFF16, RegularPrecisionFormat.DNG)) {
            val bayerDng = format == RegularPrecisionFormat.DNG
            val extension = if (bayerDng) "dng" else "tiff"
            val originalBytes = if (bayerDng) listedPointBayerDngBytes() else catalogSrgbTiff16(.5f)
            val originalName = "typed-catalog-original.$extension"
            val projectName = "Catalog ${format.name} reconnect"
            val identity = RegularPrecisionSource.Identity(sha256(originalBytes), originalBytes.size.toLong(), 3, 2)
            Fixture(context).use { fixture ->
                val storage = fixture.contextFor(context)
                val catalogStore = RegularCatalogStore(storage)
                val original = fixture.createPrecisionCatalogDocument(originalName, originalBytes)
                val alternate = fixture.createPrecisionCatalogDocument("verified-original.$extension", originalBytes)
                val receiver = fixture.createMedia(png(8, 56))
                val archive = fixture.createMedia(byteArrayOf())
                val pickers = PickerResults(allowCatalogBackup = true, expectBayerDng = bayerDng)

                fun readCatalog() = runBlocking {
                    val result = withTimeout(15_000L) { catalogStore.load() }
                    checkNotNull((result as? RegularCatalogStore.Result.Ok)?.value) { "Catalog read failed: $result" }
                }

                fun openReconnect() {
                    tap("Options")
                    panelAction("workspace-command-open_project")
                    awaitText("My editable projects")
                    clickDialog(projectName)
                    clickDialog("Open project")
                    awaitText(reconnectTitle)
                    val ready = dialogText(useCatalogOriginal) and isEnabled()
                    compose.waitUntil(15_000) { compose.onAllNodes(ready).fetchSemanticsNodes().size == 1 }
                    compose.onNode(ready).assertIsDisplayed()
                    assertNull(pickers.pendingContract)
                }

                ActivityScenario.launch(MainActivity::class.java).use { host ->
                    mount(host, fixture, pickers)
                    openCatalog()
                    if (bayerDng) compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.IMPORT_DNG)
                    panelAction(if (bayerDng) Tags.IMPORT_DNG else Tags.IMPORT)
                    deliver(pickers, ActivityResultContracts.OpenDocument::class.java, original)
                    awaitText("Photo added to the catalog.")
                    val imported = fixture.catalog()
                    val item = imported.query().single()
                    val asset = requireNotNull(imported.sourceAsset(item.sourceAssetId))
                    assertEquals(original.toString(), asset.uri)
                    assertEquals(format, asset.precisionFormat)
                    assertEquals(identity, asset.precisionIdentity())
                    select(item.id)
                    panelAction(Tags.OPEN_EDITS)
                    val opened = awaitNative(fixture) { it.uri == original && it.precision == identity }
                    assertEquals(format, opened.precisionFormat)
                    assertEquals("regular-catalog:" + asset.id, opened.sourceId)
                    val exposure = compose.onNodeWithContentDescription("Adjust Exposure")
                    compose.waitUntil(15_000) { exposure.isDisplayed() }
                    exposure.performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(-1f)) }
                    awaitNative(fixture) { it.ownerId == opened.ownerId && it.document == namedRecipe }

                    tap("Options")
                    panelAction("workspace-command-save")
                    awaitText("Save editable project")
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(projectName)
                    clickDialog("Save")
                    awaitText("Project saved on your phone")
                    val saved = requireNotNull(ProjectStore.loadNamed(storage, projectName))
                    assertEquals(projectName, saved.project.name)
                    assertEquals(original, saved.content.image)
                    assertEquals(namedRecipe, saved.content.document)
                    assertNotNull(saved.content.linkedWork)
                    awaitNative(fixture) {
                        it.ownerId == opened.ownerId && it.savedRef == saved.project && it.clean == namedRecipe
                    }

                    tap("Options")
                    tap("New Photo")
                    deliver(pickers, ActivityResultContracts.PickVisualMedia::class.java, receiver)
                    val prior = awaitNative(fixture) { it.uri == receiver && it.ownerId != opened.ownerId }
                    val priorRef = requireNotNull(fixture.nativeRef())

                    openCatalog()
                    compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.BACKUP)
                    panelAction(Tags.BACKUP)
                    panelAction(CatalogBackupTags.WRITE)
                    deliver(pickers, ActivityResultContracts.CreateDocument::class.java, archive)
                    awaitText("Catalog backup verified.")
                    val archived = fixture.catalog().dehydrate()
                    val archiveBytes = fixture.read(archive)
                    assertEquals(archived, RegularCatalogCodec.read(archiveBytes.inputStream()).catalog.dehydrate())
                    val parked = fixture.parkPrecisionCatalogDocument(originalName, "retained-original.$extension")
                    panelAction(CatalogBackupTags.READ)
                    deliver(pickers, ActivityResultContracts.OpenDocument::class.java, archive)
                    awaitText("One original photo needs relinking.")
                    val link = CatalogBackupTags.link(asset.id)
                    compose.onNodeWithTag(CatalogBackupTags.LIST).performScrollToKey(link)
                    panelAction(link)
                    deliver(pickers, ActivityResultContracts.OpenDocument::class.java, alternate)
                    awaitText("Original photo verified.")
                    panelAction(CatalogBackupTags.RESTORE)
                    awaitText("Catalog backup restored.")
                    panelAction(CatalogBackupTags.CLOSE)
                    panelAction(Tags.CLOSE)

                    val repaired = readCatalog()
                    val relinked = asset.copy(uri = alternate.toString())
                    val relinkedCatalog = archived.copy(sources = listOf(relinked))
                    assertEquals(relinkedCatalog, repaired.catalog.dehydrate())
                    assertEquals(item, repaired.catalog.item(item.id))
                    assertEquals(prior, fixture.native())
                    assertEquals(priorRef, fixture.nativeRef())

                    fun assertCatalogUnchanged() {
                        val current = readCatalog()
                        assertEquals(repaired.identity, current.identity)
                        assertEquals(relinkedCatalog, current.catalog.dehydrate())
                    }

                    if (!bayerDng) {
                        openReconnect()
                        val changedBytes = catalogSrgbTiff16(.625f)
                        assertNotEquals(identity.sha256, sha256(changedBytes))
                        fixture.replace(alternate, changedBytes)
                        try {
                            clickDialog(useCatalogOriginal)
                            val refusal = "The Catalog original could not be verified."
                            awaitText(refusal)
                            compose.onNode(dialogText(refusal)).assertIsDisplayed()
                            assertNull(pickers.pendingContract)
                            assertEquals(prior, fixture.native())
                            assertEquals(priorRef, fixture.nativeRef())
                            assertEquals(saved, ProjectStore.loadNamed(storage, projectName))
                            assertCatalogUnchanged()
                            assertArrayEquals(changedBytes, fixture.read(alternate))
                            clickDialog("Cancel")
                            compose.waitUntil(15_000) {
                                compose.onAllNodes(dialogText(reconnectTitle)).fetchSemanticsNodes().isEmpty()
                            }
                        } finally {
                            fixture.replace(alternate, originalBytes)
                        }
                    }

                    openReconnect()
                    clickDialog(useCatalogOriginal)
                    awaitText("Saved project opened with the verified Catalog original.")
                    val reopened = awaitNative(fixture) {
                        it.ownerId != prior.ownerId && it.uri == alternate && it.savedRef == saved.project
                    }
                    assertEquals(opened.sourceId, reopened.sourceId)
                    assertEquals(format, reopened.precisionFormat)
                    assertEquals(identity, reopened.precision)
                    assertEquals(namedRecipe, reopened.document)
                    assertEquals(namedRecipe, reopened.clean)
                    assertEquals(saved, ProjectStore.loadNamed(storage, projectName))
                    assertCatalogUnchanged()
                    assertNull(pickers.pendingContract)
                    assertArrayEquals(originalBytes, fixture.read(parked))
                    assertArrayEquals(originalBytes, fixture.read(alternate))
                    assertArrayEquals(archiveBytes, fixture.read(archive))
                }
            }
        }
    }

    @Test fun labelsCheckedCatalogPhotosAtomicallyAndClearsOnlyThoseLabels() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val originalBytes = png(8, 27)
            val otherBytes = png(8, 54)
            val original = fixture.createMedia(originalBytes)
            val other = fixture.createMedia(otherBytes)
            val first = UUID.randomUUID()
            val copy = UUID.randomUUID()
            val unchecked = UUID.randomUUID()
            val alreadyClear = UUID.randomUUID()
            val checked = setOf(first, copy)
            val copiedRecipe = EditDocument(grade = Grade(exposure = .6f))
            val changedRecipe = EditDocument(grade = Grade(exposure = -.4f))
            fun accepted(update: RegularCatalog.Update) = (update as RegularCatalog.Update.Accepted).catalog
            fun source(uri: Uri, bytes: ByteArray) =
                RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(bytes), bytes.size.toLong())

            fixture.changeCatalog { initial ->
                val imported = accepted(initial.importOriginal(source(original, originalBytes), first,
                    UUID.randomUUID(), "Lakeshore"))
                val copied = accepted(imported.virtualCopy(first, 1, copy, UUID.randomUUID(), "Lakeshore copy"))
                val edited = accepted(copied.edit(copy, 1, UUID.randomUUID(), copiedRecipe))
                val withClear = accepted(edited.virtualCopy(first, 1, alreadyClear, UUID.randomUUID(), "No label yet"))
                val withOther = accepted(withClear.importOriginal(source(other, otherBytes), unchecked,
                    UUID.randomUUID(), "Leave out"))
                val item = requireNotNull(withOther.item(unchecked))
                withOther.updateItem(item.id, item.version, item.metadata.copy(
                    rating = 3, colorLabel = RegularCatalog.ColorLabel.GREEN
                ))
            }

            fun inDialog(label: String) = compose.onNode(hasText(label, substring = false) and hasAnyAncestor(isDialog()))

            fun chooseLabel(label: String, copyName: String = "Lakeshore copy", includeClear: Boolean = false) {
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.LABEL_PHOTOS)
                panelAction(Tags.LABEL_PHOTOS)
                awaitText("Label photos")
                inDialog("Apply label").assertIsNotEnabled()
                compose.onNodeWithTag(Tags.collectionCandidate(copy)).assertTextContains("$copyName · Virtual copy")
                val targets = if (includeClear) checked + alreadyClear else checked
                for (id in targets) {
                    compose.onNodeWithTag(Tags.collectionCandidate(id)).assertIsOff().performClick().assertIsOn()
                }
                compose.onNodeWithTag(Tags.collectionCandidate(unchecked)).assertIsOff()
                if (!includeClear) compose.onNodeWithTag(Tags.collectionCandidate(alreadyClear)).assertIsOff()
                inDialog("Apply label").assertIsNotEnabled()
                panelAction(Tags.GROUP_LABEL)
                val choices = listOf("No label", "Red", "Yellow", "Green", "Blue", "Purple")
                val optionTag = "${Tags.GROUP_LABEL}-${choices.indexOf(label)}"
                compose.onNodeWithTag(optionTag).assertTextContains(label).assertIsDisplayed().performClick()
                inDialog("Apply label").assertIsEnabled()
            }

            fun expectedLabels(snapshot: RegularCatalog.Snapshot, label: RegularCatalog.ColorLabel?) =
                snapshot.copy(items = snapshot.items.map { item ->
                    if (item.id in checked) {
                        item.copy(version = item.version + 1, metadata = item.metadata.copy(colorLabel = label))
                    } else item
                })

            lateinit var dirty: NativeRegularState
            lateinit var cleared: RegularCatalog.Snapshot
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                select(first)
                panelAction(Tags.OPEN_ORIGINAL)
                val opened = awaitNative(fixture) { it.uri == original }
                val golden = hasText("Golden", substring = false) and isEnabled()
                compose.waitUntil(15_000) { compose.onAllNodes(golden).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(golden).assertIsDisplayed().performClick()
                dirty = awaitNative(fixture) { it.ownerId == opened.ownerId && it.document != opened.document }

                openCatalog()
                val initial = fixture.catalog().dehydrate()
                chooseLabel("Red")
                inDialog("Cancel").assertIsEnabled().performClick()
                assertEquals(initial, fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())

                chooseLabel("Blue")
                val newName = "Updated copy"
                fixture.changeCatalog { catalog ->
                    val previous = requireNotNull(catalog.item(copy))
                    val edited = accepted(catalog.edit(copy, previous.version, UUID.randomUUID(), changedRecipe))
                    edited.renameItem(copy, requireNotNull(edited.item(copy)).version, newName)
                }
                val changed = fixture.catalog().dehydrate()
                assertNotEquals(initial.items.single { it.id == copy }.head, changed.items.single { it.id == copy }.head)
                inDialog("Apply label").performClick()
                awaitText("The catalog changed. Check the refreshed entries before trying again.")
                assertEquals(changed, fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())

                chooseLabel("Blue", newName)
                inDialog("Apply label").performClick()
                awaitText("Color labels updated.")
                val labeled = expectedLabels(changed, RegularCatalog.ColorLabel.BLUE)
                assertEquals(labeled, fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())

                chooseLabel("No label", newName, includeClear = true)
                inDialog("Apply label").performClick()
                cleared = expectedLabels(labeled, null)
                compose.waitUntil(15_000) { fixture.catalog().item(first)?.metadata?.colorLabel == null }
                val actualClear = fixture.catalog().dehydrate()
                assertEquals(cleared, actualClear)
                assertEquals(labeled.items.single { it.id == alreadyClear },
                    actualClear.items.single { it.id == alreadyClear })
                assertEquals(dirty, fixture.native())
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                val options = compose.onNode(hasTestTag("workspace-options") and isEnabled())
                val canvas = compose.onNodeWithContentDescription("Photo editing canvas. Tap to hide or show tools.")
                compose.waitUntil(15_000) { options.isDisplayed() && canvas.isDisplayed() }
                openCatalog()
                assertEquals(cleared, fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())
                assertArrayEquals(originalBytes, fixture.read(original))
                assertArrayEquals(otherBytes, fixture.read(other))
            }
        }
    }

    @Test fun typedCatalogBayerDngRetainsDevelopEditsAndOriginalThroughNamedOpenAndColdRelink() {
        verifyTypedCatalogPrecision(bayerDng = true)
    }

    @Test fun catalogImportsRegisteredCameraRawSetAtomicallyIntoTheSelectedFolder() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        Fixture(context).use { fixture ->
            fun rawAsset(name: String) = instrumentation.context.assets.open("raw_samples/$name").use { it.readBytes() }
            val d1hBytes = rawAsset("nikon_d1h_raw_pixls_5364.nef")
            val d2hBytes = rawAsset("nikon_d2h_raw_pixls_5632.nef")
            val d1h = fixture.createPrecisionCatalogDocument("Nikon D1H.nef", d1hBytes)
            val d2h = fixture.createPrecisionCatalogDocument("Nikon D2H.nef", d2hBytes)
            val sources = mapOf(d1h to (RegularRawCameraCapability.NIKON_D1H_UNCOMPRESSED_12 to d1hBytes),
                d2h to (RegularRawCameraCapability.NIKON_D2H_UNCOMPRESSED_12 to d2hBytes))
            val unsupportedBytes = png(8, 61)
            val unsupported = fixture.createPrecisionCatalogDocument("Unsupported.nef", unsupportedBytes)
            val protectedBytes = png(8, 27)
            val protectedUri = fixture.createMedia(protectedBytes)
            val folderId = UUID.randomUUID()
            val folderName = "Camera RAW set"
            val outsideId = UUID.randomUUID()
            fixture.changeCatalog { initial ->
                val withFolder = (initial.createFolder(folderId, folderName) as RegularCatalog.Update.Accepted).catalog
                withFolder.importOriginal(RegularCatalog.SourceAsset(UUID.randomUUID(), protectedUri.toString(),
                    sha256(protectedBytes), protectedBytes.size.toLong()), outsideId, UUID.randomUUID(), "Outside folder")
            }
            val before = fixture.catalog().dehydrate()

            fun showRawFolder() {
                compose.onNodeWithTag(Tags.LIST).performScrollToKey("catalog-folders")
                panelAction("regular-catalog-folders")
                awaitText("Catalog folders")
                fun folderAction(label: String) {
                    val action = compose.onNode(hasText(label, substring = false) and hasAnyAncestor(isDialog()))
                    if (!action.isDisplayed()) action.performScrollTo()
                    action.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                }
                folderAction(folderName)
                folderAction("Show folder photos")
                compose.onNodeWithTag("regular-catalog-folders").assertTextContains("Folder · $folderName")
            }
            fun assertOriginals() {
                for ((uri, expected) in sources) assertArrayEquals(expected.second, fixture.read(uri))
                assertArrayEquals(unsupportedBytes, fixture.read(unsupported))
                assertArrayEquals(protectedBytes, fixture.read(protectedUri))
            }

            lateinit var dirty: NativeRegularState
            lateinit var published: RegularCatalog.Snapshot
            lateinit var importedIds: Set<UUID>
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                val pickers = PickerResults(expectMultipleCameraRaw = true)
                mount(host, fixture, pickers)
                tap("Options")
                tap("New Photo")
                deliver(pickers, ActivityResultContracts.PickVisualMedia::class.java, protectedUri)
                val initial = awaitNative(fixture) { it.uri == protectedUri }
                val golden = hasText("Golden", substring = false) and isEnabled()
                compose.waitUntil(15_000) { compose.onAllNodes(golden).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(golden).assertIsDisplayed().performClick()
                dirty = awaitNative(fixture) { it.ownerId == initial.ownerId && it.document != initial.document }
                openCatalog()
                showRawFolder()
                fun pick(uris: List<Uri>) {
                    compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.IMPORT_MULTIPLE_CAMERA_RAW)
                    compose.onNodeWithTag(Tags.IMPORT_MULTIPLE_CAMERA_RAW).assertTextContains("Import camera RAW set…")
                    panelAction(Tags.IMPORT_MULTIPLE_CAMERA_RAW)
                    compose.waitUntil(15_000) {
                        pickers.pendingContract == ActivityResultContracts.OpenMultipleDocuments::class.java
                    }
                    compose.runOnIdle { pickers.deliverMultiple(uris) }
                }
                pick(emptyList())
                assertEquals(before, fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())
                pick(listOf(d1h, unsupported))
                awaitText("This camera RAW does not match a registered camera variant.")
                assertEquals(before, fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())

                // The picker can coalesce identical URIs. The case alias exercises Catalog normalization.
                val duplicate = d1h.buildUpon().scheme("CONTENT").build()
                pick(listOf(d1h, d2h, d1h, duplicate))
                awaitText("2 photos added to the catalog.")
                val catalog = fixture.catalog()
                published = catalog.dehydrate()
                val items = catalog.query(RegularCatalog.Query(folderId = folderId))
                assertEquals(2, items.size)
                val importedSourceIds = items.map { it.sourceAssetId }.toSet()
                assertEquals(2, importedSourceIds.size)
                importedIds = items.map { it.id }.toSet()
                val imported = items.associate { item ->
                    assertEquals(folderId, item.folderId)
                    assertEquals(RegularCatalog.ItemOrigin.Original, item.origin)
                    assertEquals(EditDocument(), item.head.document())
                    val source = requireNotNull(catalog.sourceAsset(item.sourceAssetId))
                    Uri.parse(source.uri) to source
                }
                assertEquals(sources.keys, imported.keys)
                for ((uri, expected) in sources) {
                    val (camera, bytes) = expected
                    val source = imported.getValue(uri)
                    assertEquals(camera.sampleSha256, sha256(bytes))
                    assertEquals(camera, source.rawCamera)
                    assertEquals(camera.format, source.precisionFormat)
                    assertEquals(RegularPrecisionSource.Identity(camera.sampleSha256, bytes.size.toLong(),
                        camera.width, camera.height), source.precisionIdentity())
                }
                assertEquals(before.items, published.items.filterNot { it.id in importedIds })
                assertEquals(before.sources, published.sources.filterNot { it.id in importedSourceIds })
                assertEquals(before.folders, published.folders)
                assertEquals(dirty, fixture.native())
                assertOriginals()
            }
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                showRawFolder()
                val list = compose.onNodeWithTag(Tags.LIST)
                for (id in importedIds) {
                    list.performScrollToKey(Tags.item(id))
                    compose.onNodeWithTag(Tags.item(id)).assertIsDisplayed()
                }
                compose.onNodeWithTag(Tags.item(outsideId)).assertDoesNotExist()
                assertEquals(published, fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())
                assertOriginals()
            }
        }
    }

    @Test fun catalogCameraRawKeepsActualNefEditsThroughNamedOpenBackupAndMixedNativeBatch() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val bytes = instrumentation.context.assets.open("raw_samples/nikon_d1h_raw_pixls_5364.nef")
            .use { it.readBytes() }
        val camera = RegularRawCameraCapability.NIKON_D1H_UNCOMPRESSED_12
        val identity = RegularPrecisionSource.Identity(sha256(bytes), bytes.size.toLong(), camera.width, camera.height)
        assertEquals(camera.sampleSha256, identity.sha256)
        val root = File(context.filesDir, "regular-hdr-v1")
        check(root.isDirectory || root.mkdirs())
        val media = Files.createTempDirectory(root.toPath(), "catalog-camera-raw-").toFile()
        fun target(name: String, content: ByteArray): Uri =
            FileProvider.getUriForFile(context, context.packageName + ".hdrmerge",
                File(media, name).apply { writeBytes(content) })
        fun openBackup() {
            openCatalog()
            compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.BACKUP)
            panelAction(Tags.BACKUP)
        }
        try {
            val source = target("original.nef", bytes)
            val relink = target("relinked.nef", bytes)
            val changed = target("changed.nef", bytes.copyOf().apply {
                this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte()
            })
            val archive = target("camera catalog.gzrc", byteArrayOf())
            val output = target("checked output.png", byteArrayOf(1, 3, 5))
            val alias = escapedFileProviderAlias(context.contentResolver, source)
            val edited = EditDocument(grade = Grade(exposure = -1f))
            lateinit var asset: RegularCatalog.SourceAsset
            lateinit var item: RegularCatalog.Item
            Fixture(context).use { original ->
                val picker = PickerResults(allowCatalogBackup = true, expectCameraRaw = true,
                    expectedPhotoExportTitle = "GZEditorPro_16bit.png")
                ActivityScenario.launch(MainActivity::class.java).use { host ->
                    mount(host, original, picker)
                    openCatalog()
                    compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.IMPORT_CAMERA_RAW)
                    panelAction(Tags.IMPORT_CAMERA_RAW)
                    deliver(picker, ActivityResultContracts.OpenDocument::class.java, source)
                    awaitText("Photo added to the catalog.")
                    item = original.catalog().query().single()
                    asset = requireNotNull(original.catalog().sourceAsset(item.sourceAssetId))
                    assertEquals(camera, asset.rawCamera)
                    assertEquals(identity, asset.precisionIdentity())
                    select(item.id)
                    panelAction(Tags.EXIF_ORIGINAL)
                    awaitText("Original RAW EXIF")
                    awaitText("Camera maker · NIKON CORPORATION")
                    awaitText("Camera model · NIKON D1H")
                    tap("Close details")
                    assertEquals(item, original.catalog().item(item.id))
                    assertArrayEquals(bytes, original.read(source))
                    try {
                        original.replace(source, original.read(changed))
                        panelAction(Tags.EXIF_ORIGINAL)
                        awaitText("The catalog original changed or its RAW EXIF could not be read.")
                        compose.onNodeWithText("Camera model · NIKON D1H").assertDoesNotExist()
                        tap("Close details")
                    } finally {
                        original.replace(source, bytes)
                    }
                    assertEquals(item, original.catalog().item(item.id))
                    tap("Batch export…")
                    awaitText("Choose 16-bit PNG or TIFF for RAW photos.")
                    tap("16-bit sRGB PNG")
                    compose.onNodeWithText("Choose output folder…").assertIsEnabled()
                    val tiff = compose.onNodeWithText("16-bit Display P3 TIFF", substring = false)
                    if (!tiff.isDisplayed()) tiff.performScrollTo()
                    tiff.assertIsDisplayed().assertIsEnabled().performClick()
                    compose.onNodeWithText("Choose output folder…").assertIsEnabled()
                    tap("Back to catalog")
                    select(item.id)
                    panelAction(Tags.OPEN_EDITS)
                    val opened = awaitNative(original) { it.uri == source && it.precision == identity }
                    assertEquals(camera.format, opened.precisionFormat)
                    assertEquals("regular-catalog:${asset.id}", opened.sourceId)
                    val exposure = compose.onNodeWithContentDescription("Adjust Exposure")
                    compose.waitUntil(15_000) { exposure.isDisplayed() }
                    exposure.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(-1f)) }
                    awaitNative(original) { it.ownerId == opened.ownerId && it.document == edited }
                    tap("Options")
                    panelAction("workspace-command-save")
                    awaitText("Save editable project")
                    val name = "Camera RAW Catalog"
                    compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
                    tap("Save")
                    awaitText("Project saved on your phone")
                    val saved = awaitNative(original) { it.ownerId == opened.ownerId && it.savedRef?.name == name }
                    tap("Options")
                    panelAction("workspace-command-open_project")
                    awaitText(name)
                    compose.onNodeWithText(name).performScrollTo().performClick()
                    tap("Open project")
                    val reopened = awaitNative(original) { it.ownerId != saved.ownerId && it.savedRef == saved.savedRef }
                    assertEquals(edited, reopened.document)
                    assertEquals(camera.format, reopened.precisionFormat)
                    assertEquals(identity, reopened.precision)
                    tap("Options")
                    panelAction("workspace-command-export")
                    compose.waitUntil(15_000) {
                        picker.pendingContract == ActivityResultContracts.StartActivityForResult::class.java
                    }
                    val request = requireNotNull(original.pendingExport())
                    val frozen = requireNotNull(PhotoExportRequest.decode(request))
                    assertTrue(frozen.protectCatalogOriginal)
                    assertEquals(identity, frozen.precision)
                    assertEquals(camera.format, frozen.precisionFormat)
                    deliver(picker, ActivityResultContracts.StartActivityForResult::class.java, alias)
                    awaitRetry(original, request.id)
                    awaitText("Export failed: Export destination cannot overwrite the original.")
                    assertArrayEquals(bytes, original.read(source))
                    tap("Retry export")
                    deliver(picker, ActivityResultContracts.StartActivityForResult::class.java, output)
                    compose.waitUntil(60_000) { original.pendingExport() == null }
                    DataInputStream(original.read(output).inputStream()).use {
                        assertEquals(-8552249625308161526L, it.readLong())
                        assertEquals(13, it.readInt())
                        assertEquals(0x49484452, it.readInt())
                        assertEquals(identity.width, it.readInt())
                        assertEquals(identity.height, it.readInt())
                        assertEquals(16, it.readUnsignedByte())
                    }
                    assertArrayEquals(bytes, original.read(source))
                    openBackup()
                    panelAction(CatalogBackupTags.WRITE)
                    deliver(picker, ActivityResultContracts.CreateDocument::class.java, archive)
                    awaitText("Catalog backup verified.")
                    val wire = original.read(archive)
                    assertEquals(20, DataInputStream(wire.inputStream()).use { it.readInt(); it.readUnsignedShort() })
                    assertEquals(original.catalog().dehydrate(),
                        RegularCatalogCodec.read(wire.inputStream()).catalog.dehydrate())
                }
            }
            val originalFile = File(media, "original.nef")
            Files.move(originalFile.toPath(), File(media, "retained.nef").toPath())
            Fixture(context).use { restored ->
                val picker = PickerResults(allowCatalogBackup = true, expectCameraRaw = true)
                ActivityScenario.launch(MainActivity::class.java).use { host ->
                    mount(host, restored, picker)
                    openBackup()
                    panelAction(CatalogBackupTags.READ)
                    deliver(picker, ActivityResultContracts.OpenDocument::class.java, archive)
                    awaitText("One original photo needs relinking.")
                    val link = CatalogBackupTags.link(asset.id)
                    compose.onNodeWithTag(CatalogBackupTags.LIST).performScrollToKey(link)
                    panelAction(link)
                    deliver(picker, ActivityResultContracts.OpenDocument::class.java, changed)
                    awaitText("The selected photo does not match the backup source.")
                    compose.onNodeWithTag(CatalogBackupTags.RESTORE).assertIsNotEnabled()
                    panelAction(link)
                    deliver(picker, ActivityResultContracts.OpenDocument::class.java, relink)
                    awaitText("Original photo verified.")
                    panelAction(CatalogBackupTags.RESTORE)
                    awaitText("Catalog backup restored.")
                    val catalog = restored.catalog()
                    assertEquals(item, catalog.item(item.id))
                    val relocated = asset.copy(uri = relink.toString())
                    assertEquals(relocated, catalog.sourceAsset(asset.id))
                    val linearBytes = RegularDngTestBytes.linearRaw()
                    val linearUri = target("linear.dng", linearBytes)
                    val linear = RegularCatalog.SourceAsset(UUID.randomUUID(), linearUri.toString(),
                        sha256(linearBytes), linearBytes.size.toLong(), linearDng = RegularCatalog.LinearDng(3, 4))
                    val batchCatalog = (catalog.importOriginal(linear, UUID.randomUUID(), UUID.randomUUID(), "Linear")
                        as RegularCatalog.Update.Accepted).catalog
                    for (preset in listOf(SocialPreset.ORIGINAL, SocialPreset.INSTAGRAM_SQUARE)) {
                        val selection = batchCatalog.query().map { selected ->
                            RegularBatchExport.Selection(selected.id, selected.version, selected.head.id,
                                listOf(RegularBatchExport.Request(UUID.randomUUID(), selected.metadata.name,
                                    "content://catalog-batch/tree/outputs",
                                    ExportSettings(format = ImageExportFormat.PNG, preset = preset), nativePng16 = true)))
                        }
                        val job = RegularBatchExport.freeze(UUID.randomUUID(), batchCatalog, selection)
                        val wire = ByteArrayOutputStream().also { RegularBatchExportCodec.write(job, it) }.toByteArray()
                        assertEquals(18, DataInputStream(wire.inputStream()).use { it.readInt(); it.readUnsignedShort() })
                        val decoded = RegularBatchExportCodec.read(wire.inputStream()).job
                        assertEquals(job.items, decoded.items)
                        assertEquals(setOf(relocated, linear), decoded.items.map { it.source }.toSet())
                    }
                    assertArrayEquals(bytes, restored.read(relink))
                    assertArrayEquals(bytes, File(media, "retained.nef").readBytes())
                }
            }
        } finally {
            check(media.deleteRecursively())
        }
    }

    @Test fun typedCatalogLinearDngRetainsDevelopEditsAndOriginalThroughNamedOpenAndColdRelink() {
        verifyTypedCatalogPrecision(bayerDng = false, linearDng = true)
    }

    @Test fun typedCatalogDisplayP3Png16KeepsItsProfileThroughNamedReopenExportAndRelink() {
        verifyTypedCatalogPrecision(bayerDng = false, displayP3 = true)
    }

    @Test fun typedCatalogEmbeddedSrgbPng16RetainsProfileThroughNamedReopenExportAndRelink() {
        verifyTypedCatalogPrecision(bayerDng = false, embeddedSrgb = true)
    }

    @Test fun typedCatalogGrayAlphaPng16KeepsNamedSourceAndNativeSamplesThroughRelink() {
        verifyTypedCatalogPrecision(bayerDng = false, grayAlpha = true)
    }

    @Test fun taggedCatalogTiff16KeepsOriginalProfileThroughNamedReopenExportAndRelink() {
        verifyTypedCatalogPrecision(bayerDng = false, taggedTiff = true)
    }

    private fun verifyTypedCatalogPrecision(
        bayerDng: Boolean, displayP3: Boolean = false, embeddedSrgb: Boolean = false, taggedTiff: Boolean = false,
        linearDng: Boolean = false, grayAlpha: Boolean = false
    ) {
        val dng = bayerDng || linearDng
        val format = when {
            dng -> RegularPrecisionFormat.DNG
            taggedTiff -> RegularPrecisionFormat.TIFF16
            else -> RegularPrecisionFormat.PNG16
        }
        val extension = when {
            dng -> "dng"
            taggedTiff -> "tiff"
            else -> "png"
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val providerRoot = File(context.filesDir, "regular-hdr-v1")
        check(providerRoot.mkdirs() || providerRoot.isDirectory)
        val folder = Files.createTempDirectory(providerRoot.toPath(), "catalog-png16-").toFile()
        fun uri(name: String) = FileProvider.getUriForFile(context, context.packageName + ".hdrmerge", File(folder, name))
        fun document(name: String, bytes: ByteArray): Uri {
            File(folder, name).writeBytes(bytes)
            return uri(name)
        }
        fun workspaceOption(command: String) {
            tap("Options")
            panelAction("workspace-command-$command")
        }
        fun openBackup() {
            openCatalog()
            compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.BACKUP)
            panelAction(Tags.BACKUP)
        }
        val originalName = "original precision"
        val copyName = "Precision edit copy"
        val project = when {
            bayerDng -> "Named Catalog Bayer DNG"
            linearDng -> "Named Catalog LinearRaw"
            displayP3 -> "Catalog Display P3 PNG16"
            embeddedSrgb -> "Catalog embedded sRGB16"
            grayAlpha -> "Catalog Gray Alpha PNG16"
            taggedTiff -> "Named Catalog TIFF16"
            else -> "Named Catalog PNG16"
        }
        try {
            Fixture(context).use { original ->
                Fixture(context).use { restored ->
                    val p3Profile = if (displayP3) PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.DISPLAY_P3) else null
                    if (p3Profile != null) assertEquals(
                        "f8ca23ac787e3ea2da1a82b85d2c08c1da3999cb7a6a6eb57ef85116f631c436", sha256(p3Profile)
                    )
                    val srgbProfile = if (embeddedSrgb) PrecisionWorkingProfiles.bytes(PrecisionTiff16.ColorSpace.SRGB)
                        else null
                    if (srgbProfile != null) assertEquals(
                        "eb6cc98bea01536a45646fc1fbe57f0de8ae79440734fea099a9fe5672e2e262", sha256(srgbProfile)
                    )
                    val originalBytes = when {
                        bayerDng -> listedPointBayerDngBytes()
                        linearDng -> RegularDngTestBytes.linearRaw()
                        taggedTiff -> catalogSrgbTiff16(.5f)
                        p3Profile != null -> independentlyPackedDisplayP3Png16(p3Profile)
                        grayAlpha -> independentlyPackedSrgbGrayAlphaPng16()
                        else -> catalogSrgbPng16(32_768, srgbProfile)
                    }
                    if (srgbProfile != null) {
                        val firstRow = independentCatalogPng16Rows(originalBytes, srgbProfile).first()
                        assertEquals(32_768, firstRow[0])
                        assertEquals(32_776, firstRow[3])
                    }
                    val source = document("$originalName.$extension", originalBytes)
                    val alias = escapedFileProviderAlias(context.contentResolver, source)
                    val sentinel = byteArrayOf(18, 32, 48)
                    val output = document("native output.png", sentinel)
                    val p3Output = if (displayP3) document("managed output.png", sentinel) else null
                    val archive = document("precision catalog.gzrc", byteArrayOf())
                    val linked = document("relinked precision.$extension", originalBytes)
                    val differentBytes = if (bayerDng) originalBytes.copyOf().apply {
                        val label = toString(Charsets.ISO_8859_1).indexOf("Independent Inset Bayer")
                        check(label >= 0)
                        this[label] = 'J'.code.toByte()
                    } else if (linearDng) RegularDngTestBytes.invalidLinearRawPlane()
                    else if (taggedTiff) catalogSrgbTiff16(.625f)
                    else if (grayAlpha) originalBytes.copyOf().also { changed ->
                        // Only the legal sRGB intent byte changes. Dimensions, samples and length still match.
                        val png = ByteBuffer.wrap(changed)
                        assertEquals(1, png.getInt(33))
                        assertEquals(0x73524742, png.getInt(37))
                        changed[41] = 2
                        png.putInt(42, CRC32().apply { update(changed, 37, 5) }.value.toInt())
                    } else catalogSrgbPng16(33_000)
                    val different = document("different precision.$extension", differentBytes)
                    val native = RegularPrecisionSource.Identity(sha256(originalBytes), originalBytes.size.toLong(),
                        3, if (linearDng) 4 else 2)
                    if (linearDng) assertEquals(RegularDngTestBytes.linearRawIdentity, native)
                    if (bayerDng) assertEquals(RegularPrecisionSource.Identity(
                        "343bd869c5c0e05879084575fd44ea200ae7769a743c868041164c26566d9ee5", 650, 3, 2
                    ), native)
                    val edited = EditDocument(grade = Grade(exposure = -1f))
                    lateinit var asset: RegularCatalog.SourceAsset
                    lateinit var originalItem: RegularCatalog.Item
                    lateinit var copy: RegularCatalog.Item

                    val sender = PickerResults(
                        allowCatalogBackup = true, expectedPhotoExportTitle = "GZEditorPro_16bit.png",
                        expectBayerDng = dng
                    )
                    ActivityScenario.launch(MainActivity::class.java).use { host ->
                        mount(host, original, sender)
                        openCatalog()
                        if (dng) compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.IMPORT_DNG)
                        panelAction(if (dng) Tags.IMPORT_DNG else Tags.IMPORT)
                        deliver(sender, ActivityResultContracts.OpenDocument::class.java, source)
                        awaitText("Photo added to the catalog.")
                        originalItem = original.catalog().query().single()
                        asset = requireNotNull(original.catalog().sourceAsset(originalItem.sourceAssetId))
                        assertEquals(originalName, originalItem.metadata.name)
                        assertEquals(source.toString(), asset.uri)
                        assertEquals(if (dng || displayP3 || taggedTiff) null else RegularCatalog.Png16Srgb(3, 2),
                            asset.png16Srgb)
                        assertEquals(if (taggedTiff) RegularCatalog.Tiff16(3, 2, RegularWorkingProfile.SRGB) else null,
                            asset.tiff16)
                        assertEquals(if (displayP3) RegularCatalog.Png16DisplayP3(3, 2) else null, asset.png16DisplayP3)
                        assertEquals(if (bayerDng) RegularCatalog.BayerDng(3, 2) else null, asset.bayerDng)
                        assertEquals(if (linearDng) RegularCatalog.LinearDng(3, 4) else null, asset.linearDng)
                        assertEquals(format, asset.precisionFormat)
                        assertEquals(native, asset.precisionIdentity())
                        select(originalItem.id)
                        if (!dng) compose.onNodeWithTag(Tags.IPTC_ORIGINAL).assertDoesNotExist()
                        tap("Batch export…")
                        awaitText(when {
                            dng -> "Choose 16-bit PNG or TIFF for DNG photos."
                            else -> "Choose a 16-bit output profile for native Catalog photos."
                        })
                        compose.onNodeWithText("Choose output folder…").assertIsNotEnabled()
                        if (dng) {
                            val nativeFormat = compose.onNodeWithText("16-bit sRGB PNG")
                            if (!nativeFormat.isDisplayed()) nativeFormat.performScrollTo()
                            nativeFormat.assertIsDisplayed().assertIsEnabled().performClick()
                            compose.onNodeWithText("Choose output folder…").assertIsEnabled()
                            val p3Png = compose.onNodeWithText("16-bit Display P3 PNG", substring = false)
                            if (!p3Png.isDisplayed()) p3Png.performScrollTo()
                            p3Png.assertIsDisplayed().assertIsEnabled().performClick()
                            compose.onNodeWithText("Choose output folder…").assertIsEnabled()
                        } else if (displayP3 || taggedTiff || grayAlpha) {
                            val nativeFormat = compose.onNodeWithText(
                                if (grayAlpha) "16-bit sRGB PNG" else "16-bit Display P3 PNG", substring = false)
                            if (!nativeFormat.isDisplayed()) nativeFormat.performScrollTo()
                            nativeFormat.assertIsDisplayed().assertIsEnabled().performClick()
                            if (grayAlpha) nativeFormat.assertIsSelected()
                            compose.onNodeWithText("Choose output folder…").assertIsEnabled()
                        }
                        tap("Back to catalog")

                        select(originalItem.id)
                        panelAction(Tags.OPEN_EDITS)
                        val opened = awaitNative(original) { it.uri == source && it.precision == native }
                        assertEquals(format, opened.precisionFormat)
                        assertEquals("regular-catalog:${asset.id}", opened.sourceId)
                        assertEquals(EditDocument(), opened.document)
                        val exposure = compose.onNodeWithContentDescription("Adjust Exposure")
                        compose.waitUntil(15_000) { exposure.isDisplayed() }
                        exposure.performSemanticsAction(SemanticsActions.SetProgress) { set ->
                            assertTrue(set(-1f))
                        }
                        assertEquals(edited, awaitNative(original) { it.ownerId == opened.ownerId && it.document == edited }.document)
                        openCatalog()
                        select(originalItem.id)
                        panelAction(Tags.COPY_CURRENT_EDITS)
                        compose.onNodeWithTag(Tags.NAME).performTextReplacement(copyName)
                        panelAction(Tags.SUBMIT_NAME)
                        awaitText("Virtual copy created from your current edits.")
                        copy = original.catalog().query().single { it.id != originalItem.id }
                        assertEquals(copyName, copy.metadata.name)
                        assertEquals(asset.id, copy.sourceAssetId)
                        assertEquals(RegularCatalog.ItemOrigin.VirtualCopy(originalItem.id), copy.origin)
                        assertEquals(edited, copy.head.document())
                        assertEquals(EditDocument(), original.catalog().item(originalItem.id)?.head?.document())
                        panelAction(Tags.CLOSE)

                        workspaceOption("save")
                        awaitText("Save editable project")
                        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(project)
                        tap("Save")
                        awaitText("Project saved on your phone")
                        val named = awaitNative(original) { it.ownerId == opened.ownerId && it.savedRef != null }
                        assertEquals(project, named.savedRef?.name)
                        workspaceOption("open_project")
                        awaitText(project)
                        compose.onNodeWithText(project, substring = false).performScrollTo()
                            .assertIsDisplayed().performClick()
                        tap("Open project")
                        val reopened = awaitNative(original) {
                            it.ownerId != named.ownerId && it.savedRef == named.savedRef && it.precision == native
                        }
                        assertEquals(edited, reopened.document)
                        assertEquals(format, reopened.precisionFormat)
                        assertEquals(opened.sourceId, reopened.sourceId)
                        assertEquals(source, reopened.uri)

                        fun protectedPng(command: String, destination: Uri, p3Delivery: Boolean) {
                            workspaceOption(command)
                            compose.waitUntil(15_000) {
                                sender.pendingContract == ActivityResultContracts.StartActivityForResult::class.java
                            }
                            val request = requireNotNull(original.pendingExport())
                            val frozen = requireNotNull(PhotoExportRequest.decode(request))
                            assertEquals(p3Delivery, frozen.displayP3Png)
                            assertEquals(native, frozen.precision)
                            assertEquals(format, frozen.precisionFormat)
                            assertEquals(edited, frozen.edits)
                            if (!p3Delivery) {
                                assertTrue(frozen.protectCatalogOriginal)
                                val oldWire = frozen.copy(protectCatalogOriginal = false).encode()
                                assertEquals(frozen.copy(protectCatalogOriginal = false),
                                    PhotoExportRequest.decode(request.copy(recipe = oldWire)))
                            }
                            deliver(sender, ActivityResultContracts.StartActivityForResult::class.java, alias)
                            awaitRetry(original, request.id)
                            compose.waitUntil(15_000) {
                                compose.onAllNodesWithText("Export failed: Export destination cannot overwrite the original.")
                                    .fetchSemanticsNodes().isNotEmpty()
                            }
                            assertArrayEquals(originalBytes, original.read(source))
                            assertArrayEquals(sentinel, original.read(destination))
                            tap("Retry export")
                            compose.waitUntil(15_000) {
                                sender.pendingContract == ActivityResultContracts.StartActivityForResult::class.java
                            }
                            assertEquals(request.recipe, original.pendingExport()?.recipe)
                            deliver(sender, ActivityResultContracts.StartActivityForResult::class.java, destination)
                            val dimensions = "${native.width} × ${native.height}"
                            val savedText = if (p3Delivery) "Saved $dimensions · 16-bit PNG · Display P3"
                                else "Saved $dimensions · 16-bit PNG"
                            compose.waitUntil(15_000) {
                                compose.onAllNodesWithText(savedText, substring = true).fetchSemanticsNodes().isNotEmpty() &&
                                    original.pendingExport() == null
                            }
                        }
                        protectedPng("export", output, p3Delivery = false)
                        if (p3Profile != null && p3Output != null) {
                            val srgb = independentlyReadProfilePng16(original.read(output))
                            assertCatalogProfileSample(intArrayOf(36133, 15062, 5154), srgb)
                            protectedPng("export_display_p3_png", p3Output, p3Delivery = true)
                            val p3 = independentlyReadProfilePng16(original.read(p3Output), p3Profile)
                            assertCatalogProfileSample(intArrayOf(33557, 16326, 8086), p3)
                        } else if (grayAlpha) {
                            assertCatalogGrayAlphaPng16MinusOneEv(original.read(output))
                        } else {
                            // The embedded sRGB source declares media-relative colorimetric intent.
                            val samples = independentCatalogPng16Rows(
                                original.read(output), expectedSrgbIntent = if (srgbProfile != null) 1 else 0,
                                expectedHeight = native.height
                            )
                            if (bayerDng) {
                                // ActiveArea black levels, eight 320-valued red donors, and -1 EV in linear light.
                                val repaired = intArrayOf(28146, 30581, 36483)
                                val reference = intArrayOf(28146, 27927, 34127)
                                repaired.indices.forEach { i ->
                                    assertEquals(repaired[i].toDouble(), samples[1][i + 3].toDouble(), 1.0)
                                    assertEquals(reference[i].toDouble(), samples[0][i].toDouble(), 1.0)
                                }
                            } else if (linearDng) {
                                // LinearRaw gray .25 at -1 EV yields .125 before the sRGB transfer.
                                assertEquals(4, samples.size)
                                samples.forEach { row -> assertTrue(row.all { it == 25_465 }) }
                            } else if (taggedTiff) {
                                // Independent SDR transfer of .25, .125 and .0625 after -1 EV.
                                listOf(35_199, 25_465, 18_173).forEachIndexed { index, expected ->
                                    assertEquals(expected.toDouble(), samples[0][index].toDouble(), 1.0)
                                }
                            } else {
                                assertEquals(23_644, samples[0][0])
                                assertEquals(23_650, samples[0][3])
                            }
                        }
                        assertArrayEquals(originalBytes, original.read(source))
                        if (linearDng) {
                            val legacyBytes = listedPointBayerDngBytes()
                            val legacyUri = document("batch Bayer original.dng", legacyBytes)
                            val bayer = RegularCatalog.SourceAsset(UUID.randomUUID(), legacyUri.toString(),
                                sha256(legacyBytes), legacyBytes.size.toLong(), bayerDng = RegularCatalog.BayerDng(3, 2))
                            val catalog = (original.catalog().importOriginal(bayer, UUID.randomUUID(),
                                UUID.randomUUID(), "Batch Bayer") as RegularCatalog.Update.Accepted).catalog
                            val selected = catalog.query().filter { it.id == copy.id || it.sourceAssetId == bayer.id }
                            assertEquals(2, selected.size)
                            for (preset in listOf(SocialPreset.ORIGINAL, SocialPreset.INSTAGRAM_SQUARE)) {
                                val requests = selected.map { item ->
                                    RegularBatchExport.Selection(item.id, item.version, item.head.id,
                                        listOf(RegularBatchExport.Request(UUID.randomUUID(), item.metadata.name,
                                            "content://catalog-batch/tree/outputs",
                                            ExportSettings(format = ImageExportFormat.PNG, preset = preset), nativePng16 = true)))
                                }
                                val job = RegularBatchExport.freeze(UUID.randomUUID(), catalog, requests)
                                val bytes = ByteArrayOutputStream().also { RegularBatchExportCodec.write(job, it) }.toByteArray()
                                assertEquals(17, DataInputStream(bytes.inputStream()).use { it.readInt(); it.readUnsignedShort() })
                                val restoredJob = RegularBatchExportCodec.read(bytes.inputStream()).job
                                assertEquals(job.items, restoredJob.items)
                                assertEquals(setOf(asset, bayer), restoredJob.items.map { it.source }.toSet())
                            }
                            assertArrayEquals(legacyBytes, original.read(legacyUri))
                        }

                        openBackup()
                        panelAction(CatalogBackupTags.WRITE)
                        deliver(sender, ActivityResultContracts.CreateDocument::class.java, archive)
                        awaitText("Catalog backup verified.")
                        val written = original.read(archive)
                        val version = when {
                            linearDng -> 19
                            taggedTiff -> 16
                            displayP3 -> 11
                            bayerDng -> 10
                            else -> 9
                        }
                        assertEquals(version,
                            DataInputStream(written.inputStream()).use { it.readInt(); it.readUnsignedShort() })
                        assertEquals(original.catalog().dehydrate(),
                            RegularCatalogCodec.read(written.inputStream()).catalog.dehydrate())
                        if (dng || displayP3 || taggedTiff) {
                            val forged = when {
                                linearDng -> dngBackupWithWrongCrop(written, version = 19, type = 5, height = 4)
                                bayerDng -> dngBackupWithWrongCrop(written)
                                taggedTiff -> tiffBackupWithWrongProfile(written)
                                else -> displayP3BackupWithSrgbIdentity(written, differentBytes)
                            }
                            val declared = when {
                                linearDng -> asset.copy(linearDng = RegularCatalog.LinearDng(2, 4))
                                bayerDng -> asset.copy(bayerDng = RegularCatalog.BayerDng(2, 2))
                                taggedTiff -> asset.copy(tiff16 = RegularCatalog.Tiff16(3, 2, RegularWorkingProfile.DISPLAY_P3))
                                else -> asset.copy(sha256 = sha256(differentBytes), byteLength = differentBytes.size.toLong())
                            }
                            val decoded = RegularCatalogCodec.read(forged.inputStream()).catalog
                            assertEquals(declared, decoded.sourceAsset(asset.id))
                            val before = original.catalog().dehydrate()
                            panelAction(CatalogBackupTags.READ)
                            deliver(sender, ActivityResultContracts.OpenDocument::class.java,
                                document("wrong typed declaration.gzrc", forged))
                            // The candidate relink matches the declared bytes exactly. Its decoded crop or profile differs.
                            awaitText("One original photo needs relinking.")
                            val link = CatalogBackupTags.link(asset.id)
                            compose.onNodeWithTag(CatalogBackupTags.LIST).performScrollToKey(link)
                            panelAction(link)
                            deliver(sender, ActivityResultContracts.OpenDocument::class.java, if (dng || taggedTiff) linked else different)
                            awaitText("The selected photo does not match the backup source.")
                            compose.onNodeWithTag(CatalogBackupTags.RESTORE).assertIsNotEnabled()
                            assertEquals(before, original.catalog().dehydrate())
                        }
                    }

                    val sourceFile = File(folder, "$originalName.$extension")
                    val parked = File(folder, "original retained.$extension")
                    Files.move(sourceFile.toPath(), parked.toPath())
                    val receiver = PickerResults(allowCatalogBackup = true, expectBayerDng = dng)
                    ActivityScenario.launch(MainActivity::class.java).use { host ->
                        mount(host, restored, receiver)
                        openBackup()
                        panelAction(CatalogBackupTags.READ)
                        deliver(receiver, ActivityResultContracts.OpenDocument::class.java, archive)
                        awaitText("One original photo needs relinking.")
                        val link = CatalogBackupTags.link(asset.id)
                        compose.onNodeWithTag(CatalogBackupTags.LIST).performScrollToKey(link)
                        panelAction(link)
                        deliver(receiver, ActivityResultContracts.OpenDocument::class.java, different)
                        awaitText("The selected photo does not match the backup source.")
                        compose.onNodeWithTag(CatalogBackupTags.RESTORE).assertIsNotEnabled()
                        panelAction(link)
                        deliver(receiver, ActivityResultContracts.OpenDocument::class.java, linked)
                        awaitText("Original photo verified.")
                        panelAction(CatalogBackupTags.RESTORE)
                        awaitText("Catalog backup restored.")
                        val accepted = restored.catalog()
                        assertEquals(asset.copy(uri = linked.toString()), accepted.sourceAsset(asset.id))
                        assertEquals(originalItem, accepted.item(originalItem.id))
                        assertEquals(copy, accepted.item(copy.id))
                        panelAction(CatalogBackupTags.CLOSE)
                        select(copy.id)
                        panelAction(Tags.OPEN_EDITS)
                        val reopened = awaitNative(restored) { it.uri == linked && it.precision == native }
                        assertEquals(format, reopened.precisionFormat)
                        assertEquals(edited, reopened.document)
                        assertEquals("regular-catalog:${asset.id}", reopened.sourceId)
                        if (displayP3 || embeddedSrgb || taggedTiff || grayAlpha) {
                            compose.waitUntil(15_000) {
                                compose.onAllNodesWithTag("regular-develop-tools").fetchSemanticsNodes().isNotEmpty()
                            }
                            val tools = compose.onNodeWithTag("regular-develop-tools")
                            tools.performScrollToNode(hasText("Color profile"))
                            tap("Color profile")
                            val profile = if (displayP3) "Display P3" else "sRGB"
                            awaitText("Source · $profile   Interpreted · $profile   Working · Automatic")
                            if (embeddedSrgb) {
                                tools.performScrollToNode(hasText("Proof", substring = false))
                                tap("Proof")
                                tap("Display P3")
                                awaitText("Output proof · Display P3")
                                awaitNative(restored) {
                                    it.ownerId == reopened.ownerId && it.document == edited && it.precision == native
                                }
                            }
                        }
                    }
                    Files.move(parked.toPath(), sourceFile.toPath())
                    assertArrayEquals(originalBytes, original.read(source))
                    assertArrayEquals(originalBytes, restored.read(linked))
                }
            }
        } finally {
            folder.deleteRecursively()
        }
    }

    private fun assertCatalogProfileSample(rgb: IntArray, samples: IntArray) {
        rgb.indices.forEach { i -> assertEquals(rgb[i].toDouble(), samples[i].toDouble(), 1.0) }
        assertEquals(12345, samples[3])
    }

    private fun displayP3BackupWithSrgbIdentity(bytes: ByteArray, srgb: ByteArray): ByteArray = bytes.copyOf().apply {
        val wire = ByteBuffer.wrap(this)
        assertEquals(0x475A5243, wire.int)
        assertEquals(11, wire.short.toInt())
        assertEquals(1, wire.int)
        wire.position(wire.position() + 16)
        val uriByteLength = wire.int
        wire.position(wire.position() + uriByteLength)
        wire.putLong(srgb.size.toLong())
        wire.put(MessageDigest.getInstance("SHA-256").digest(srgb))
        assertEquals(3, wire.get().toInt())
        assertEquals(3, wire.int)
        assertEquals(2, wire.int)
        val footer = size - 32
        MessageDigest.getInstance("SHA-256").digest(copyOfRange(0, footer)).copyInto(this, footer)
    }

    private fun tiffBackupWithWrongProfile(bytes: ByteArray): ByteArray = bytes.copyOf().apply {
        val wire = ByteBuffer.wrap(this)
        assertEquals(0x475A5243, wire.int)
        assertEquals(16, wire.short.toInt())
        assertEquals(1, wire.int)
        wire.position(wire.position() + 16)
        val uriByteLength = wire.int
        wire.position(wire.position() + uriByteLength + 8 + 32)
        assertEquals(4, wire.get().toInt())
        assertEquals(3, wire.int)
        assertEquals(2, wire.int)
        assertEquals(0, wire.get().toInt())
        wire.put(wire.position() - 1, 1.toByte())
        val footer = size - 32
        MessageDigest.getInstance("SHA-256").digest(copyOfRange(0, footer)).copyInto(this, footer)
    }

    private fun catalogSrgbTiff16(firstRed: Float): ByteArray = ByteArrayOutputStream().also { output ->
        val space = PrecisionTiff16.ColorSpace.SRGB
        PrecisionTiff16.writeLinearRgb(3, 2, output, space, PrecisionWorkingProfiles.bytes(space)) { _, row ->
            for (x in 0..2) {
                row[x * 3] = firstRed + x * .01f
                row[x * 3 + 1] = .25f
                row[x * 3 + 2] = .125f
            }
        }
    }.toByteArray()

    private fun dngBackupWithWrongCrop(
        bytes: ByteArray, version: Int = 10, type: Int = 2, height: Int = 2
    ): ByteArray = bytes.copyOf().apply {
        val wire = ByteBuffer.wrap(this)
        assertEquals(0x475A5243, wire.int)
        assertEquals(version, wire.short.toInt())
        assertEquals(1, wire.int)
        wire.position(wire.position() + 16)
        val uriByteLength = wire.int
        wire.position(wire.position() + uriByteLength + 8 + 32)
        assertEquals(type, wire.get().toInt())
        val widthOffset = wire.position()
        assertEquals(3, wire.int)
        assertEquals(height, wire.int)
        wire.putInt(widthOffset, 2)
        val footer = size - 32
        MessageDigest.getInstance("SHA-256").digest(copyOfRange(0, footer)).copyInto(this, footer)
    }

    private fun catalogSrgbPng16(
        firstRed: Int, icc: ByteArray? = null, xmp: ByteArray? = null, exif: ByteArray? = null
    ): ByteArray = ByteArrayOutputStream().also { result ->
        DataOutputStream(result).use { png ->
            png.writeLong(0x89504E470D0A1A0AUL.toLong())
            val header = ByteArrayOutputStream()
            DataOutputStream(header).use {
                it.writeInt(3)
                it.writeInt(2)
                it.write(byteArrayOf(16, 2, 0, 0, 0))
            }
            chunk(png, "IHDR", header.toByteArray())
            if (icc == null) {
                chunk(png, "sRGB", byteArrayOf(0))
            } else {
                val compressedIcc = ByteArrayOutputStream()
                DeflaterOutputStream(compressedIcc).use { it.write(icc) }
                chunk(png, "iCCP", "Catalog sRGB".encodeToByteArray() + byteArrayOf(0, 0) + compressedIcc.toByteArray())
            }
            val compressed = ByteArrayOutputStream()
            DataOutputStream(DeflaterOutputStream(compressed)).use { rows ->
                repeat(2) {
                    rows.writeByte(0)
                    for (red in listOf(firstRed, 32_776, 40_000)) {
                        rows.writeShort(red)
                        rows.writeShort(16_384)
                        rows.writeShort(49_152)
                    }
                }
            }
            exif?.let { chunk(png, "eXIf", it) }
            chunk(png, "IDAT", compressed.toByteArray())
            xmp?.let { chunk(png, "iTXt", "XML:com.adobe.xmp".encodeToByteArray() + ByteArray(5) + it) }
            chunk(png, "IEND", byteArrayOf())
        }
    }.toByteArray()

    private fun independentCatalogPng16Rows(
        bytes: ByteArray, embeddedIcc: ByteArray? = null, expectedSrgbIntent: Int = 0, expectedHeight: Int = 2
    ): List<IntArray> {
        val compressed = ByteArrayOutputStream()
        var sawProfile = false
        DataInputStream(bytes.inputStream()).use { input ->
            assertEquals(0x89504E470D0A1A0AUL.toLong(), input.readLong())
            while (true) {
                val length = input.readInt()
                assertTrue(length in 0..4096)
                val tag = ByteArray(4).also(input::readFully)
                val data = ByteArray(length).also(input::readFully)
                assertEquals(CRC32().apply { update(tag); update(data) }.value.toInt(), input.readInt())
                when (tag.toString(Charsets.US_ASCII)) {
                    "IHDR" -> DataInputStream(data.inputStream()).use {
                        assertEquals(3, it.readInt())
                        assertEquals(expectedHeight, it.readInt())
                        assertArrayEquals(byteArrayOf(16, 2, 0, 0, 0), it.readBytes())
                    }
                    "sRGB" -> {
                        assertNull(embeddedIcc)
                        assertArrayEquals(byteArrayOf(expectedSrgbIntent.toByte()), data)
                        sawProfile = true
                    }
                    "iCCP" -> {
                        assertFalse(sawProfile)
                        val end = data.indexOf(0)
                        assertEquals("Catalog sRGB", String(data, 0, end, Charsets.ISO_8859_1))
                        assertEquals(0, data[end + 1].toInt())
                        val actual = InflaterInputStream(data.inputStream(end + 2, data.size - end - 2))
                            .use { it.readBytes() }
                        assertArrayEquals(requireNotNull(embeddedIcc), actual)
                        sawProfile = true
                    }
                    "IDAT" -> compressed.write(data)
                    "IEND" -> {
                        assertEquals(-1, input.read())
                        break
                    }
                }
            }
        }
        assertTrue(sawProfile)
        return DataInputStream(InflaterInputStream(compressed.toByteArray().inputStream())).use {
            List(expectedHeight) { _ ->
                assertEquals(0, it.readUnsignedByte())
                IntArray(9) { _ -> it.readUnsignedShort() }
            }.also { _ -> assertEquals(-1, it.read()) }
        }
    }

    @Test fun unreadableCatalogRecoversVerifiedBackupAndRetainsExactDamagedBytes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val original = png(8, 89)
            val source = fixture.createMedia(original)
            val asset = RegularCatalog.SourceAsset(UUID.randomUUID(), source.toString(), sha256(original), original.size.toLong())
            val itemId = UUID.randomUUID()
            val copyId = UUID.randomUUID()
            val originalRevision = UUID.randomUUID()
            val copyRevision = UUID.randomUUID()
            fun accept(update: RegularCatalog.Update) = (update as RegularCatalog.Update.Accepted).catalog
            fixture.changeCatalog { initial ->
                val imported = accept(initial.importOriginal(asset, itemId, originalRevision, "Archive original"))
                val copied = accept(imported.virtualCopy(itemId, 1, copyId, UUID.randomUUID(), "Archive copy"))
                copied.edit(copyId, 1, copyRevision, EditDocument(grade = Grade(exposure = .35f)))
            }
            val archived = fixture.catalog()
            val directory = fixture.contextFor(context).filesDir.resolve(RegularCatalogStore.DIRECTORY_NAME)
            val published = directory.resolve(RegularCatalogStore.PUBLISHED_FILE_NAME)
            val backupBytes = published.readBytes()
            val backup = fixture.createMedia(backupBytes)
            val otherArchive = accept(archived.edit(copyId, 2, UUID.randomUUID(),
                EditDocument(grade = Grade(exposure = -.35f))))
            val otherBackup = ByteArrayOutputStream().also { RegularCatalogCodec.write(otherArchive, it) }.toByteArray()
            assertNotEquals(sha256(backupBytes), sha256(otherBackup))

            fun retainedFiles(): List<File> = directory.listFiles().orEmpty()
                .filter { it.name.startsWith(RegularCatalogStore.UNREADABLE_DIR_PREFIX) }
                .map { it.resolve(RegularCatalogStore.PUBLISHED_FILE_NAME) }
                .filter { it.isFile }

            val empty = ByteArray(0)
            published.writeBytes(empty)
            val unreadable = runBlocking { RegularCatalogStore(fixture.contextFor(context)).loadForRecovery() }
            assertEquals(RegularCatalogStore.Failure.CORRUPT, (unreadable as RegularCatalogStore.Result.Failed).reason)
            assertEquals(0L, unreadable.unreadable?.byteLength)
            assertEquals(sha256(empty), unreadable.unreadable?.sha256)

            val pickers = PickerResults(allowCatalogBackup = true)
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, pickers)
                fun openRecovery() {
                    tap("Options")
                    compose.onNodeWithTag("workspace-command-open_catalog").performScrollTo()
                        .assertIsDisplayed().assertIsEnabled().performClick()
                    awaitText("Recover catalog from backup…")
                    tap("Recover catalog from backup…")
                    awaitText("Recover unreadable catalog")
                }

                fun reviewBackup() {
                    compose.onNodeWithTag(CatalogBackupTags.LIST).performScrollToKey(CatalogBackupTags.READ)
                    panelAction(CatalogBackupTags.READ)
                    deliver(pickers, ActivityResultContracts.OpenDocument::class.java, backup)
                    awaitText("2 catalog items · 0 collections")
                    awaitText("Recover catalog")
                }

                fun closeRecovery() {
                    panelAction(CatalogBackupTags.CLOSE)
                    tap("Close catalog")
                }

                openRecovery()
                reviewBackup()
                panelAction(CatalogBackupTags.CANCEL)
                assertArrayEquals(empty, published.readBytes())
                assertTrue(retainedFiles().isEmpty())

                reviewBackup()
                val damaged = byteArrayOf(0, 23, 91, 4, -7, 0)
                published.writeBytes(damaged)
                panelAction(CatalogBackupTags.RESTORE)
                awaitText("The backup or unreadable catalog changed. Reopen Catalog and review the backup again.")
                assertArrayEquals(damaged, published.readBytes())
                assertTrue(retainedFiles().isEmpty())
                closeRecovery()

                openRecovery()
                reviewBackup()
                fixture.replace(backup, otherBackup)
                panelAction(CatalogBackupTags.RESTORE)
                awaitText("The backup or unreadable catalog changed. Reopen Catalog and review the backup again.")
                assertArrayEquals(damaged, published.readBytes())
                val retainedEarlier = retainedFiles().single()
                assertArrayEquals(damaged, retainedEarlier.readBytes())
                closeRecovery()

                fixture.replace(backup, backupBytes)
                openRecovery()
                reviewBackup()
                panelAction(CatalogBackupTags.RESTORE)
                awaitText("Catalog recovered. The unreadable file was kept on this device.")
                compose.onNodeWithTag(Tags.PANEL).assertExists()
                val restored = fixture.catalog()
                assertEquals(archived.dehydrate(), restored.dehydrate())
                assertEquals(asset, restored.sourceAsset(asset.id))
                assertEquals(originalRevision, restored.item(itemId)?.head?.id)
                assertEquals(copyRevision, restored.item(copyId)?.head?.id)
                assertEquals(asset.id, restored.item(copyId)?.sourceAssetId)
                assertArrayEquals(damaged, retainedEarlier.readBytes())
                assertTrue(retainedFiles().all { it.readBytes().contentEquals(damaged) })
                assertArrayEquals(original, fixture.read(source))
                assertArrayEquals(backupBytes, fixture.read(backup))
            }
        }
    }

    @Test fun unreadableCatalogRecoversEditsWithMissingOriginalAndChecksTheReviewedBackup() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val original = png(8, 89)
            val mismatch = png(8, 91)
            val source = fixture.createMedia(original)
            val asset = RegularCatalog.SourceAsset(UUID.randomUUID(), source.toString(), sha256(original), original.size.toLong())
            val itemId = UUID.randomUUID()
            val copyId = UUID.randomUUID()
            val copyRevision = UUID.randomUUID()
            fun accept(update: RegularCatalog.Update) = (update as RegularCatalog.Update.Accepted).catalog
            fixture.changeCatalog { initial ->
                val imported = accept(initial.importOriginal(asset, itemId, UUID.randomUUID(), "Offline original"))
                val copied = accept(imported.virtualCopy(itemId, 1, copyId, UUID.randomUUID(), "Offline copy"))
                copied.edit(copyId, 1, copyRevision, EditDocument(grade = Grade(exposure = .35f)))
            }
            val archived = fixture.catalog()
            val root = fixture.contextFor(context).filesDir.resolve(RegularCatalogStore.DIRECTORY_NAME)
            val published = root.resolve(RegularCatalogStore.PUBLISHED_FILE_NAME)
            val backupBytes = published.readBytes()
            val backup = fixture.createMedia(backupBytes)
            val altered = accept(archived.edit(copyId, 2, UUID.randomUUID(), EditDocument(grade = Grade(exposure = -.35f))))
            val alteredBytes = ByteArrayOutputStream().also { RegularCatalogCodec.write(altered, it) }.toByteArray()
            assertNotEquals(sha256(backupBytes), sha256(alteredBytes))

            val damaged = byteArrayOf(0, 23, 91, 4, -7, 0)
            published.writeBytes(damaged)
            fixture.replace(source, mismatch)

            fun retainedFiles(): List<File> = root.listFiles().orEmpty()
                .filter { it.name.startsWith(RegularCatalogStore.UNREADABLE_DIR_PREFIX) }
                .map { it.resolve(RegularCatalogStore.PUBLISHED_FILE_NAME) }
                .filter { it.isFile }

            val pickers = PickerResults(allowCatalogBackup = true)
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, pickers)
                fun reviewOfflineRecovery() {
                    tap("Options")
                    compose.onNodeWithTag("workspace-command-open_catalog").performScrollTo()
                        .assertIsDisplayed().assertIsEnabled().performClick()
                    awaitText("Recover catalog from backup…")
                    tap("Recover catalog from backup…")
                    awaitText("Recover unreadable catalog")
                    compose.onNodeWithTag(CatalogBackupTags.LIST).performScrollToKey(CatalogBackupTags.READ)
                    panelAction(CatalogBackupTags.READ)
                    deliver(pickers, ActivityResultContracts.OpenDocument::class.java, backup)
                    awaitText("One original photo needs relinking.")
                    compose.onNodeWithTag(CatalogBackupTags.RESTORE).assertIsNotEnabled()
                    compose.onNodeWithTag(CatalogBackupTags.LIST).performScrollToKey(CatalogBackupTags.KEEP_MISSING)
                    awaitText("Recover with missing originals")
                }

                reviewOfflineRecovery()
                fixture.replace(backup, alteredBytes)
                panelAction(CatalogBackupTags.KEEP_MISSING)
                awaitText("The backup or unreadable catalog changed. Reopen Catalog and review the backup again.")
                assertArrayEquals(damaged, published.readBytes())
                panelAction(CatalogBackupTags.CLOSE)
                tap("Close catalog")

                fixture.replace(backup, backupBytes)
                reviewOfflineRecovery()
                panelAction(CatalogBackupTags.KEEP_MISSING)
                awaitText("Catalog recovered. The unreadable file was kept on this device.")
                val restored = fixture.catalog()
                assertEquals(archived.dehydrate(), restored.dehydrate())
                assertEquals(copyRevision, restored.item(copyId)?.head?.id)
                assertEquals(asset, restored.sourceAsset(asset.id))
                val retained = retainedFiles()
                assertTrue(retained.isNotEmpty())
                assertTrue(retained.all { it.readBytes().contentEquals(damaged) })
                assertArrayEquals(mismatch, fixture.read(source))
                assertArrayEquals(backupBytes, fixture.read(backup))
            }
        }
    }

    @Test fun legacyCatalogBackupRestoresItsOriginalIdentityAndExportsTheCurrentSchema() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val originalBytes = png(8, 21, stored = true)
            val retainedBytes = png(8, 72, stored = true)
            val source = fixture.createMedia(originalBytes)
            val retainedSource = fixture.createMedia(retainedBytes)
            val sourceId = UUID(0L, 110L)
            val itemId = UUID(0L, 120L)
            val headId = UUID(0L, 130L)
            val undoId = UUID(0L, 140L)
            val collectionId = UUID(0L, 150L)
            val photoName = "Archive photo"
            val collectionName = "Archive picks"
            val head = EditDocument(grade = Grade(exposure = .25f),
                masks = listOf(LocalMask(centerX = .41f, exposure = .16f)))
            val undo = EditDocument(grade = Grade(exposure = .10f))
            val ids = listOf(sourceId, itemId, headId, undoId, collectionId)
            val payload = ByteArrayOutputStream().also { buffer ->
                DataOutputStream(buffer).use { wire ->
                    fun uuid(id: UUID) {
                        wire.writeLong(id.mostSignificantBits)
                        wire.writeLong(id.leastSignificantBits)
                    }
                    fun text(value: String) {
                        val bytes = value.toByteArray(Charsets.UTF_8)
                        wire.writeInt(bytes.size)
                        wire.write(bytes)
                    }
                    // The legacy envelope predates item origins and folder records.
                    wire.writeInt(0x475a5243)
                    wire.writeShort(1)
                    wire.writeInt(1)
                    uuid(sourceId)
                    text(source.toString())
                    wire.writeLong(originalBytes.size.toLong())
                    wire.write(MessageDigest.getInstance("SHA-256").digest(originalBytes))
                    wire.writeInt(1)
                    uuid(itemId)
                    uuid(sourceId)
                    wire.writeLong(2)
                    text(photoName)
                    wire.writeByte(4)
                    wire.writeByte(1)
                    wire.writeInt(1)
                    text("night")
                    wire.writeInt(1)
                    wire.writeInt(0)
                    uuid(headId)
                    text(EditDocumentCodec.encode(head))
                    uuid(undoId)
                    text(EditDocumentCodec.encode(undo))
                    wire.writeInt(1)
                    uuid(collectionId)
                    wire.writeLong(2)
                    text(collectionName)
                    wire.writeInt(1)
                    uuid(itemId)
                    wire.writeInt(ids.size)
                    ids.forEach(::uuid)
                }
            }.toByteArray()
            val legacy = payload + MessageDigest.getInstance("SHA-256").digest(payload)
            val expectedSource = RegularCatalog.SourceAsset(sourceId, source.toString(),
                sha256(originalBytes), originalBytes.size.toLong())
            val expectedCollection = RegularCatalog.Collection(collectionId, 2, collectionName, setOf(itemId))
            fun assertLegacyRecords(catalog: RegularCatalog) {
                assertEquals(expectedSource, catalog.sourceAsset(sourceId))
                val photo = requireNotNull(catalog.item(itemId))
                assertEquals(RegularCatalog.ItemOrigin.Unrecorded, photo.origin)
                assertEquals(sourceId, photo.sourceAssetId)
                assertEquals(2L, photo.version)
                assertEquals(RegularCatalog.Metadata(photoName, rating = 4, flag = RegularCatalog.Flag.PICKED,
                    tags = setOf("night")), photo.metadata)
                assertEquals(headId, photo.head.id)
                assertEquals(head, photo.head.document())
                assertEquals(undoId, photo.undo.single().id)
                assertEquals(undo, photo.undo.single().document())
                assertTrue(photo.redo.isEmpty())
                assertEquals(expectedCollection, catalog.collection(collectionId))
            }
            assertEquals(1, ByteBuffer.wrap(legacy).getShort(4).toInt())
            val authored = RegularCatalogCodec.read(legacy.inputStream()).catalog
            val authoredSnapshot = authored.dehydrate()
            assertEquals(1, authored.itemCount)
            assertEquals(listOf(expectedSource), authoredSnapshot.sources)
            assertEquals(listOf(expectedCollection), authoredSnapshot.collections)
            assertTrue(authoredSnapshot.folders.isEmpty())
            assertLegacyRecords(authored)

            val archive = fixture.createMedia(legacy)
            val exported = fixture.createMedia(byteArrayOf())
            val retainedId = UUID.randomUUID()
            val retainedFolder = UUID.randomUUID()
            val retainedAsset = RegularCatalog.SourceAsset(UUID.randomUUID(), retainedSource.toString(),
                sha256(retainedBytes), retainedBytes.size.toLong())
            fixture.changeCatalog { initial ->
                val imported = (initial.importOriginal(retainedAsset, retainedId, UUID.randomUUID(), "Current photo")
                    as RegularCatalog.Update.Accepted).catalog
                val withFolder = (imported.createFolder(retainedFolder, "Current work")
                    as RegularCatalog.Update.Accepted).catalog
                withFolder.moveItemToFolder(retainedId, 1, retainedFolder)
            }
            val before = fixture.catalog().dehydrate()
            fun openBackup() {
                openCatalog()
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.BACKUP)
                panelAction(Tags.BACKUP)
            }
            val restored = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = PickerResults(allowCatalogBackup = true)
                mount(host, fixture, picker)
                openBackup()
                panelAction(CatalogBackupTags.READ)
                deliver(picker, ActivityResultContracts.OpenDocument::class.java, archive)
                awaitText("1 catalog items · 1 collections")
                assertEquals(before, fixture.catalog().dehydrate())
                panelAction(CatalogBackupTags.RESTORE)
                awaitText("Catalog backup restored.")
                val catalog = fixture.catalog()
                assertEquals(2, catalog.itemCount)
                assertEquals(before.items.single(), catalog.item(retainedId))
                assertEquals(before.sources.single(), catalog.sourceAsset(retainedAsset.id))
                assertEquals(before.folders.single(), catalog.folder(retainedFolder))
                assertLegacyRecords(catalog)
                assertArrayEquals(legacy, fixture.read(archive))
                catalog.dehydrate()
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = PickerResults(allowCatalogBackup = true)
                mount(host, fixture, picker)
                openCatalog()
                select(itemId)
                panelAction(Tags.OPEN_EDITS)
                awaitNative(fixture) { it.uri == source && it.document == head }
                assertEquals(restored, fixture.catalog().dehydrate())
                openBackup()
                panelAction(CatalogBackupTags.WRITE)
                deliver(picker, ActivityResultContracts.CreateDocument::class.java, exported)
                awaitText("Catalog backup verified.")
                val updated = fixture.read(exported)
                assertEquals(21, ByteBuffer.wrap(updated).getShort(4).toInt())
                val decoded = RegularCatalogCodec.read(updated.inputStream())
                assertEquals(restored, decoded.catalog.dehydrate())
            }
            assertArrayEquals(legacy, fixture.read(archive))
            assertArrayEquals(originalBytes, fixture.read(source))
            assertArrayEquals(retainedBytes, fixture.read(retainedSource))
        }
    }

    @Test fun catalogBackupVerifiesDestinationAndRestoresRelinkedRecipesWithoutReplacingOpenWork() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { original ->
            Fixture(context).use { restored ->
                val bytes = png(8, 21, stored = true)
                val different = png(8, 72, stored = true)
                assertEquals(bytes.size, different.size)
                assertNotEquals(sha256(bytes), sha256(different))
                val source = original.createMedia(bytes)
                val alias = ContentUris.withAppendedId(
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentUris.parseId(source))
                assertNotEquals(source, alias)
                assertArrayEquals(bytes, original.read(alias))
                val output = original.createMedia(byteArrayOf())
                val sentinelBytes = byteArrayOf(12, 23, 34)
                val sentinel = original.createMedia(sentinelBytes)
                val linked = restored.createMedia(bytes)
                val other = restored.createMedia(different)
                val sourceAsset = RegularCatalog.SourceAsset(UUID.randomUUID(), source.toString(),
                    sha256(bytes), bytes.size.toLong())
                val retainedAsset = RegularCatalog.SourceAsset(UUID.randomUUID(), other.toString(),
                    sha256(different), different.size.toLong())
                val sourceId = UUID.randomUUID()
                val copyId = UUID.randomUUID()
                val retainedId = UUID.randomUUID()
                val smartId = UUID.randomUUID()
                val archiveRoot = UUID.randomUUID()
                val archiveFolder = UUID.randomUUID()
                val retainedFolder = UUID.randomUUID()
                fun accept(value: RegularCatalog.Update) = (value as RegularCatalog.Update.Accepted).catalog
                original.changeCatalog { initial ->
                    val recipe = EditDocument(grade = Grade(exposure = .2f),
                        masks = listOf(LocalMask(centerX = .41f, exposure = .16f)))
                    var current = accept(initial.importOriginal(sourceAsset, sourceId, UUID.randomUUID(), "Archived photo", recipe))
                    current = accept(current.updateItem(sourceId, 1, RegularCatalog.Metadata(
                        "Archived photo", rating = 4, flag = RegularCatalog.Flag.PICKED, tags = setOf("night"))))
                    current = accept(current.createFolder(archiveRoot, "Archived work"))
                    current = accept(current.createFolder(archiveFolder, "Night shoots", archiveRoot))
                    current = accept(current.moveItemToFolder(sourceId, 2, archiveFolder))
                    current = accept(current.virtualCopy(sourceId, 3, copyId, UUID.randomUUID(), "Archived copy",
                        recipe.copy(grade = Grade(exposure = .5f))))
                    current.createSmartCollection(smartId, "Night picks",
                        RegularCatalog.SmartRule(4, RegularCatalog.Flag.PICKED, setOf("night")))
                }
                restored.changeCatalog {
                    val seeded = accept(it.importOriginal(retainedAsset, retainedId, UUID.randomUUID(), "Existing project"))
                    val local = accept(seeded.createFolder(retainedFolder, "Local work"))
                    local.moveItemToFolder(retainedId, 1, retainedFolder)
                }
                val archived = original.catalog().dehydrate()
                val retained = restored.catalog().dehydrate()
                fun openBackup() {
                    openCatalog()
                    compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.BACKUP)
                    panelAction(Tags.BACKUP)
                }

                val sender = PickerResults(allowCatalogBackup = true)
                ActivityScenario.launch(MainActivity::class.java).use { host ->
                    mount(host, original, sender)
                    openCatalog()
                    select(sourceId)
                    panelAction(Tags.OPEN_EDITS)
                    val current = awaitNative(original) { it.uri == source }
                    tap("Golden")
                    val dirty = awaitNative(original) { it.ownerId == current.ownerId && it.document != current.document }
                    openBackup()
                    fun exportTo(uri: Uri?) {
                        panelAction(CatalogBackupTags.WRITE)
                        deliver(sender, ActivityResultContracts.CreateDocument::class.java, uri)
                    }
                    exportTo(null)
                    assertEquals(0, original.read(output).size)
                    exportTo(alias)
                    awaitText("Choose a new, empty document for the backup.")
                    assertArrayEquals(bytes, original.read(source))
                    exportTo(sentinel)
                    awaitText("Choose a new, empty document for the backup.")
                    assertArrayEquals(sentinelBytes, original.read(sentinel))
                    exportTo(output)
                    awaitText("Catalog backup verified.")
                    val written = original.read(output)
                    val decoded = RegularCatalogCodec.read(written.inputStream())
                    assertEquals(written.size.toLong(), decoded.identity.byteLength)
                    assertEquals(archived, decoded.catalog.dehydrate())
                    assertEquals(archived, original.catalog().dehydrate())
                    assertEquals(dirty, original.native())
                }

                val corrupted = original.createMedia(original.read(output).also {
                    it[it.lastIndex] = (it[it.lastIndex].toInt() xor 1).toByte()
                })
                original.replace(source, different) // The old link now serves unrelated bytes on restore.
                val receiver = PickerResults(allowCatalogBackup = true)
                ActivityScenario.launch(MainActivity::class.java).use { host ->
                    mount(host, restored, receiver)
                    openCatalog()
                    select(retainedId)
                    panelAction(Tags.OPEN_ORIGINAL)
                    val current = awaitNative(restored) { it.uri == other }
                    tap("Golden")
                    val dirty = awaitNative(restored) { it.ownerId == current.ownerId && it.document != current.document }
                    openBackup()
                    fun readArchive(uri: Uri) {
                        panelAction(CatalogBackupTags.READ)
                        deliver(receiver, ActivityResultContracts.OpenDocument::class.java, uri)
                    }
                    readArchive(corrupted)
                    awaitText("Could not verify this catalog backup. Your catalog is unchanged.")
                    assertEquals(retained, restored.catalog().dehydrate())

                    fun chooseOriginal(uri: Uri) {
                        val link = CatalogBackupTags.link(sourceAsset.id)
                        compose.onNodeWithTag(CatalogBackupTags.LIST).performScrollToKey(link)
                        panelAction(link)
                        deliver(receiver, ActivityResultContracts.OpenDocument::class.java, uri)
                    }
                    readArchive(output)
                    awaitText("One original photo needs relinking.")
                    val reviewList = compose.onNodeWithTag(CatalogBackupTags.LIST)
                    reviewList.performScrollToKey("backup-merge")
                    compose.onNodeWithText("Restore merges this backup into your current catalog. A conflict stops the restore.")
                        .assertIsDisplayed()
                    reviewList.performScrollToKey("backup-relink-options")
                    compose.onNodeWithText("Choose matching originals now or relink them later.").assertIsDisplayed()
                    compose.onNodeWithTag(CatalogBackupTags.RESTORE).assertIsNotEnabled()
                    chooseOriginal(other)
                    awaitText("The selected photo does not match the backup source.")
                    compose.onNodeWithTag(CatalogBackupTags.RESTORE).assertIsNotEnabled()
                    chooseOriginal(linked)
                    awaitText("Original photo verified.")
                    panelAction(CatalogBackupTags.CANCEL)
                    assertEquals(retained, restored.catalog().dehydrate())
                    assertEquals(dirty, restored.native())

                    readArchive(output)
                    awaitText("One original photo needs relinking.")
                    chooseOriginal(linked)
                    awaitText("Original photo verified.")
                    panelAction(CatalogBackupTags.RESTORE)
                    awaitText("Catalog backup restored.")
                    val merged = restored.catalog()
                    assertEquals(3, merged.itemCount)
                    assertEquals(retained.items.single(), merged.item(retainedId))
                    assertEquals(sourceAsset.copy(uri = linked.toString()), merged.sourceAsset(sourceAsset.id))
                    assertEquals(archived.items.single { it.id == sourceId }, merged.item(sourceId))
                    assertEquals(archived.items.single { it.id == copyId }, merged.item(copyId))
                    assertEquals(archived.collections.single(), merged.collection(smartId))
                    assertEquals(retained.folders + archived.folders, merged.folders())
                    assertEquals(setOf(sourceId, copyId), merged.query(RegularCatalog.Query(folderId = archiveFolder))
                        .map { it.id }.toSet())
                    assertEquals(setOf(sourceId, copyId), merged.query(RegularCatalog.Query(smartId)).map { it.id }.toSet())
                    assertEquals(dirty, restored.native())
                }
                assertArrayEquals(different, original.read(source))
                assertArrayEquals(bytes, restored.read(linked))
                assertArrayEquals(different, restored.read(other))
                assertArrayEquals(sentinelBytes, original.read(sentinel))
            }
        }
    }

    @Test fun liveCatalogRepairsOnlyVerifiedUnavailableLinksAndRetainsTheOthersAcrossReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val originalBytes = png(8, 24, stored = true)
            val missingBytes = png(8, 41, stored = true)
            val linkedBytes = png(8, 71, stored = true)
            assertEquals(originalBytes.size, linkedBytes.size)
            assertNotEquals(sha256(originalBytes), sha256(linkedBytes))

            val originalUri = fixture.createMedia(originalBytes)
            val missingUri = fixture.createMedia(missingBytes)
            val linkedUri = fixture.createMedia(linkedBytes)
            val replacement = fixture.createMedia(originalBytes)
            val missingReplacement = fixture.createMedia(missingBytes)
            fun source(uri: Uri, bytes: ByteArray) =
                RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(bytes), bytes.size.toLong())
            val originalSource = source(originalUri, originalBytes)
            val missingSource = source(missingUri, missingBytes)
            val linkedSource = source(linkedUri, linkedBytes)
            val originalId = UUID.randomUUID()
            val copyId = UUID.randomUUID()
            val missingId = UUID.randomUUID()
            val linkedId = UUID.randomUUID()
            val collectionId = UUID.randomUUID()
            val originalRecipe = EditDocument(grade = Grade(exposure = .25f))
            val copyRecipe = EditDocument(grade = Grade(exposure = -.5f))
            val missingRecipe = EditDocument(grade = Grade(exposure = .75f))
            fun accept(result: RegularCatalog.Update) = (result as RegularCatalog.Update.Accepted).catalog
            fixture.changeCatalog { initial ->
                val original = accept(initial.importOriginal(originalSource, originalId, UUID.randomUUID(),
                    "Original with edits", originalRecipe))
                val copy = accept(original.virtualCopy(originalId, 1, copyId, UUID.randomUUID(), "Independent copy"))
                val edited = accept(copy.edit(copyId, 1, UUID.randomUUID(), copyRecipe))
                val missing = accept(edited.importOriginal(missingSource, missingId, UUID.randomUUID(),
                    "Unlocated photo", missingRecipe))
                val linked = accept(missing.importOriginal(linkedSource, linkedId, UUID.randomUUID(), "Available photo"))
                val collection = accept(linked.createCollection(collectionId, "Portfolio"))
                accept(collection.setMembership(collectionId, 1, copyId, present = true))
                    .setMembership(collectionId, 2, linkedId, present = true)
            }
            val seed = fixture.catalog().dehydrate()
            val published = fixture.contextFor(context).filesDir.resolve(RegularCatalogStore.DIRECTORY_NAME)
                .resolve(RegularCatalogStore.PUBLISHED_FILE_NAME)
            val catalogBytes = published.readBytes()
            val backup = fixture.createMedia(catalogBytes)
            val expected = seed.copy(sources = seed.sources.map {
                if (it.id == originalSource.id) it.copy(uri = replacement.toString()) else it
            })
            val fullyRestored = expected.copy(sources = expected.sources.map {
                if (it.id == missingSource.id) it.copy(uri = missingReplacement.toString()) else it
            })
            fixture.replace(originalUri, linkedBytes)
            fixture.removeMedia(missingUri)

            lateinit var dirty: NativeRegularState
            fun assertMedia(originalAtUri: ByteArray = linkedBytes, picked: ByteArray = originalBytes) {
                assertArrayEquals(originalAtUri, fixture.read(originalUri))
                assertArrayEquals(linkedBytes, fixture.read(linkedUri))
                assertArrayEquals(picked, fixture.read(replacement))
            }
            fun assertUnchanged(originalAtUri: ByteArray = linkedBytes, picked: ByteArray = originalBytes) {
                assertArrayEquals(catalogBytes, published.readBytes())
                assertEquals(seed, fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())
                assertMedia(originalAtUri, picked)
            }

            fun repairCopy(name: String) {
                select(copyId)
                compose.onNodeWithTag(Tags.REPAIR_ORIGINAL).performScrollTo()
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                awaitText("Repair original link")
                awaitText("One original photo needs relinking.")
                val sourceLink = CatalogBackupTags.link(originalSource.id)
                compose.onNodeWithTag(CatalogBackupTags.LIST).performScrollToKey(sourceLink)
                compose.onNodeWithTag(sourceLink).assertIsDisplayed()
                awaitText("Choose original for “$name”")
                compose.onNodeWithTag(CatalogBackupTags.link(missingSource.id)).assertDoesNotExist()
                compose.onNodeWithTag(CatalogBackupTags.link(linkedSource.id)).assertDoesNotExist()
                compose.onNodeWithTag(CatalogBackupTags.APPLY_REPAIR).assertIsNotEnabled()
            }

            fun chooseTargetedOriginal(picker: PickerResults, uri: Uri) {
                compose.onNodeWithTag(CatalogBackupTags.link(originalSource.id))
                    .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                deliver(picker, ActivityResultContracts.OpenDocument::class.java, uri)
                awaitText("Original photo verified.")
                compose.onNodeWithTag(CatalogBackupTags.APPLY_REPAIR).assertIsEnabled()
            }

            val pickers = PickerResults(allowCatalogBackup = true)
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, pickers)
                openCatalog()
                select(linkedId)
                panelAction(Tags.OPEN_ORIGINAL)
                val opened = awaitNative(fixture) { it.uri == linkedUri }
                val golden = compose.onNode(hasText("Golden", substring = false) and isEnabled())
                compose.waitUntil(15_000) { golden.isDisplayed() }
                golden.assertIsEnabled().performTouchInput { click() }
                dirty = awaitNative(fixture) { it.ownerId == opened.ownerId && it.document != opened.document }

                fun touch(tag: String) {
                    compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
                }
                openCatalog()
                repairCopy("Independent copy")
                chooseTargetedOriginal(pickers, replacement)
                touch(CatalogBackupTags.CANCEL)
                assertUnchanged()
                compose.onNodeWithTag(CatalogBackupTags.LIST).assertDoesNotExist()

                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.BACKUP)
                touch(Tags.BACKUP)
                val backupList = compose.onNodeWithTag(CatalogBackupTags.LIST)
                val apply = compose.onNodeWithTag(CatalogBackupTags.APPLY_REPAIR)
                fun scan() {
                    backupList.performScrollToKey(CatalogBackupTags.REPAIR)
                    touch(CatalogBackupTags.REPAIR)
                    awaitText("2 original photos need relinking.")
                    backupList.performScrollToKey(CatalogBackupTags.link(missingSource.id))
                    compose.onNodeWithTag(CatalogBackupTags.link(missingSource.id)).assertIsDisplayed()
                    apply.assertIsNotEnabled()
                }
                fun chooseSource(sourceId: UUID, uri: Uri?) {
                    val tag = CatalogBackupTags.link(sourceId)
                    backupList.performScrollToKey(tag)
                    touch(tag)
                    deliver(pickers, ActivityResultContracts.OpenDocument::class.java, uri)
                }
                fun verifyReplacement() {
                    chooseSource(originalSource.id, replacement)
                    awaitText("Original photo verified.")
                    awaitText("One replacement verified and ready to apply.")
                    apply.assertIsEnabled()
                }

                scan()
                chooseSource(originalSource.id, null)
                apply.assertIsNotEnabled()
                assertUnchanged()
                chooseSource(originalSource.id, linkedUri)
                awaitText("The selected photo does not match the catalog original.")
                apply.assertIsNotEnabled()
                assertUnchanged()
                verifyReplacement()
                touch(CatalogBackupTags.CANCEL)
                assertUnchanged()

                scan()
                verifyReplacement()
                fixture.replace(replacement, linkedBytes)
                touch(CatalogBackupTags.APPLY_REPAIR)
                awaitText("A selected replacement is missing or has different bytes. Choose the original again.")
                apply.assertIsNotEnabled()
                assertUnchanged(picked = linkedBytes)

                fixture.replace(replacement, originalBytes)
                verifyReplacement()
                fixture.replace(originalUri, originalBytes)
                touch(CatalogBackupTags.APPLY_REPAIR)
                awaitText("The original is available again. Its existing link was kept.")
                awaitText("One original photo needs relinking.")
                apply.assertIsNotEnabled()
                assertUnchanged(originalAtUri = originalBytes)

                fixture.replace(originalUri, linkedBytes)
                touch(CatalogBackupTags.CANCEL)
                scan()
                verifyReplacement()
                touch(CatalogBackupTags.APPLY_REPAIR)
                awaitText("Photo link repaired.")
                awaitText("One original photo needs relinking.")
                backupList.performScrollToKey(CatalogBackupTags.link(missingSource.id))
                compose.onNodeWithTag(CatalogBackupTags.link(missingSource.id)).assertIsDisplayed()
                apply.assertIsNotEnabled()
                assertEquals(expected, fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())
                assertMedia()

                // A backup from before the repair can still see the old location.
                touch(CatalogBackupTags.CANCEL)
                fixture.replace(originalUri, originalBytes)
                backupList.performScrollToKey(CatalogBackupTags.READ)
                touch(CatalogBackupTags.READ)
                deliver(pickers, ActivityResultContracts.OpenDocument::class.java, backup)
                awaitText("One original photo needs relinking.")
                val restore = compose.onNodeWithTag(CatalogBackupTags.RESTORE)
                restore.assertIsNotEnabled()
                chooseSource(missingSource.id, missingReplacement)
                awaitText("Original photo verified.")
                touch(CatalogBackupTags.RESTORE)
                awaitText("Catalog backup restored.")
                assertEquals(fullyRestored, fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())
                assertMedia(originalAtUri = originalBytes)
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                val repairPicker = PickerResults()
                mount(host, fixture, repairPicker)
                assertEquals(dirty, awaitNative(fixture) { it.ownerId == dirty.ownerId && it.document == dirty.document })
                openCatalog()
                select(originalId)
                panelAction(Tags.OPEN_EDITS)
                awaitText("Save this photo project, discard the unsaved changes, or cancel.")
                compose.onNodeWithText("Discard", substring = true).assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click() }
                val original = awaitNative(fixture) { it.uri == replacement && it.document == originalRecipe }
                assertEquals("regular-catalog:${originalSource.id}", original.sourceId)

                openCatalog()
                select(copyId)
                panelAction(Tags.OPEN_EDITS)
                val copy = awaitNative(fixture) { it.ownerId != original.ownerId && it.uri == replacement && it.document == copyRecipe }
                assertEquals(original.sourceId, copy.sourceId)

                openCatalog()
                select(missingId)
                panelAction(Tags.OPEN_EDITS)
                val recovered = awaitNative(fixture) {
                    it.ownerId != copy.ownerId && it.uri == missingReplacement && it.document == missingRecipe
                }
                assertEquals("regular-catalog:${missingSource.id}", recovered.sourceId)
                assertEquals(fullyRestored, fixture.catalog().dehydrate())
                assertMedia(originalAtUri = originalBytes)
                assertArrayEquals(catalogBytes, fixture.read(backup))
                val external = fixture.read(recovered.uri)
                assertArrayEquals(missingBytes, external)
                val pixels = requireNotNull(BitmapFactory.decodeByteArray(external, 0, external.size))
                try {
                    assertEquals(3, pixels.width)
                    assertEquals(2, pixels.height)
                    assertEquals(0xff295e93.toInt(), pixels.getPixel(0, 0))
                    assertEquals(0xff5287bc.toInt(), pixels.getPixel(2, 1))
                } finally {
                    pixels.recycle()
                }

                val targetedReplacement = fixture.createMedia(originalBytes)
                fixture.replace(replacement, linkedBytes)
                try {
                    openCatalog()
                    repairCopy("Independent copy")
                    chooseTargetedOriginal(repairPicker, targetedReplacement)
                    val priorCopy = requireNotNull(fixture.catalog().item(copyId))
                    fixture.changeCatalog { it.renameItem(copyId, priorCopy.version, "Renamed independent copy") }
                    val newer = fixture.catalog().dehydrate()
                    val staleApply = compose.onNodeWithTag(CatalogBackupTags.APPLY_REPAIR)
                    staleApply.assertIsEnabled().performTouchInput { click(center) }
                    awaitText("The catalog changed. Open this photo’s link repair again.")
                    assertEquals(newer, fixture.catalog().dehydrate())
                    assertEquals(recovered, fixture.native())
                    assertMedia(originalAtUri = originalBytes, picked = linkedBytes)
                    assertArrayEquals(originalBytes, fixture.read(targetedReplacement))

                    panelAction(CatalogBackupTags.CLOSE)
                    repairCopy("Renamed independent copy")
                    chooseTargetedOriginal(repairPicker, targetedReplacement)
                    compose.onNodeWithTag(CatalogBackupTags.APPLY_REPAIR).assertIsEnabled()
                        .performTouchInput { click(center) }
                    awaitText("Photo link repaired.")
                    val repaired = newer.copy(sources = newer.sources.map {
                        if (it.id == originalSource.id) it.copy(uri = targetedReplacement.toString()) else it
                    })
                    assertEquals(repaired, fixture.catalog().dehydrate())
                    assertEquals(recovered, fixture.native())
                    assertMedia(originalAtUri = originalBytes, picked = linkedBytes)
                    assertArrayEquals(missingBytes, fixture.read(missingReplacement))
                    assertArrayEquals(originalBytes, fixture.read(targetedReplacement))
                    panelAction(CatalogBackupTags.CLOSE)
                    select(copyId)
                    panelAction(Tags.OPEN_EDITS)
                    val targeted = awaitNative(fixture) {
                        it.ownerId != recovered.ownerId && it.uri == targetedReplacement && it.document == copyRecipe
                    }
                    assertEquals(original.sourceId, targeted.sourceId)
                    assertEquals(repaired, fixture.catalog().dehydrate())
                } finally {
                    fixture.replace(replacement, originalBytes)
                }
            }
        }
    }

    @Test fun catalogBackupRepairsTheMissingOriginalInTheSameCatalog() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            verifyCatalogBackupSrgbProof(fixture, context)
            val bytes = png(8, 24, stored = true)
            val otherBytes = png(8, 71, stored = true)
            assertEquals(bytes.size, otherBytes.size)
            val missing = fixture.createMedia(bytes)
            val exact = fixture.createMedia(bytes)
            val other = fixture.createMedia(otherBytes)
            val archive = fixture.createMedia(byteArrayOf())
            val source = RegularCatalog.SourceAsset(UUID.randomUUID(), missing.toString(),
                sha256(bytes), bytes.size.toLong())
            val otherSource = RegularCatalog.SourceAsset(UUID.randomUUID(), other.toString(),
                sha256(otherBytes), otherBytes.size.toLong())
            val originalId = UUID.randomUUID()
            val copyId = UUID.randomUUID()
            val otherId = UUID.randomUUID()
            val collectionId = UUID.randomUUID()
            val originalRecipe = EditDocument(grade = Grade(exposure = .25f))
            val copyRecipe = EditDocument(grade = Grade(exposure = -.5f))
            fun accept(update: RegularCatalog.Update) = (update as RegularCatalog.Update.Accepted).catalog
            fixture.changeCatalog { initial ->
                val catalog = accept(initial.importOriginal(source, originalId, UUID.randomUUID(), "Original with edits",
                    originalRecipe))
                val copy = accept(catalog.virtualCopy(originalId, 1, copyId, UUID.randomUUID(), "Independent copy"))
                val edited = accept(copy.edit(copyId, 1, UUID.randomUUID(), copyRecipe))
                val withOther = accept(edited.importOriginal(otherSource, otherId, UUID.randomUUID(), "Available photo"))
                val withCollection = accept(withOther.createCollection(collectionId, "Portfolio"))
                accept(withCollection.setMembership(collectionId, 1, originalId, present = true))
                    .setMembership(collectionId, 2, copyId, present = true)
            }
            val saved = fixture.catalog()
            val archived = saved.dehydrate()
            val expected = archived.copy(sources = archived.sources.map {
                if (it.id == source.id) it.copy(uri = exact.toString()) else it
            })
            val links = mapOf(source.id to exact.toString())
            val renamed = accept(saved.renameItem(copyId, 2, "Changed live copy"))
            val revised = accept(saved.edit(copyId, 2, UUID.randomUUID(),
                EditDocument(grade = Grade(exposure = -1f))))
            for (divergent in listOf(renamed, revised)) {
                assertThrows(RegularCatalogBackup.Conflict::class.java) {
                    RegularCatalogBackup.merge(divergent, saved, links)
                }
            }
            for (changedSource in listOf(source.copy(uri = other.toString()), source.copy(sha256 = otherSource.sha256))) {
                val divergent = RegularCatalog.adopt(archived.copy(sources = archived.sources.map {
                    if (it.id == source.id) changedSource else it
                }))
                assertThrows(RegularCatalogBackup.Conflict::class.java) {
                    RegularCatalogBackup.merge(divergent, saved, links)
                }
            }

            lateinit var dirty: NativeRegularState
            lateinit var backupBytes: ByteArray
            val pickers = PickerResults(allowCatalogBackup = true)
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, pickers)
                openCatalog()
                select(otherId)
                panelAction(Tags.OPEN_ORIGINAL)
                val opened = awaitNative(fixture) { it.uri == other }
                val golden = hasText("Golden", substring = false) and isEnabled()
                compose.waitUntil(15_000) { compose.onAllNodes(golden).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(golden).assertIsDisplayed().performClick()
                dirty = awaitNative(fixture) { it.ownerId == opened.ownerId && it.document != opened.document }
                openCatalog()
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.BACKUP)
                panelAction(Tags.BACKUP)
                panelAction(CatalogBackupTags.WRITE)
                deliver(pickers, ActivityResultContracts.CreateDocument::class.java, archive)
                awaitText("Catalog backup verified.")
                backupBytes = fixture.read(archive)
                assertEquals(archived, RegularCatalogCodec.read(backupBytes.inputStream()).catalog.dehydrate())

                fixture.removeMedia(missing)
                panelAction(CatalogBackupTags.READ)
                deliver(pickers, ActivityResultContracts.OpenDocument::class.java, archive)
                awaitText("One original photo needs relinking.")
                val link = CatalogBackupTags.link(source.id)
                fun chooseOriginal(uri: Uri) {
                    compose.onNodeWithTag(CatalogBackupTags.LIST).performScrollToKey(link)
                    panelAction(link)
                    deliver(pickers, ActivityResultContracts.OpenDocument::class.java, uri)
                }
                compose.onNodeWithTag(CatalogBackupTags.RESTORE).assertIsNotEnabled()
                chooseOriginal(other)
                awaitText("The selected photo does not match the backup source.")
                compose.onNodeWithTag(CatalogBackupTags.RESTORE).assertIsNotEnabled()
                assertEquals(archived, fixture.catalog().dehydrate())

                chooseOriginal(exact)
                awaitText("Original photo verified.")
                fixture.replace(exact, otherBytes)
                panelAction(CatalogBackupTags.RESTORE)
                awaitText("A backup photo is missing or has different bytes. Choose the original to continue.")
                assertEquals(archived, fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())

                fixture.replace(exact, bytes)
                chooseOriginal(exact)
                awaitText("Original photo verified.")
                panelAction(CatalogBackupTags.RESTORE)
                awaitText("Catalog backup restored.")
                val repaired = fixture.catalog()
                assertEquals(expected, repaired.dehydrate())
                assertSame(repaired, RegularCatalogBackup.merge(repaired, saved, links))
                assertEquals(dirty, fixture.native())
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                val recovered = awaitNative(fixture) { it.ownerId == dirty.ownerId && it.document == dirty.document }
                assertEquals(dirty, recovered)
                openCatalog()
                select(originalId)
                panelAction(Tags.OPEN_EDITS)
                compose.onNodeWithText("Discard", substring = true).assertIsEnabled().performClick()
                val original = awaitNative(fixture) { it.uri == exact && it.document == originalRecipe }
                assertEquals("regular-catalog:${source.id}", original.sourceId)

                openCatalog()
                select(copyId)
                panelAction(Tags.OPEN_EDITS)
                val copy = awaitNative(fixture) { it.ownerId != original.ownerId && it.uri == exact && it.document == copyRecipe }
                assertEquals(original.sourceId, copy.sourceId)
                assertEquals(expected, fixture.catalog().dehydrate())
                assertArrayEquals(bytes, fixture.read(exact))
                assertArrayEquals(otherBytes, fixture.read(other))
                assertArrayEquals(backupBytes, fixture.read(archive))
            }
        }
    }

    private fun verifyCatalogBackupSrgbProof(fixture: Fixture, context: Context) {
        val io = RegularCatalogBackupIo(fixture.contextFor(context), 56L * 1024 * 1024)
        fun sourceFor(bytes: ByteArray): Pair<RegularCatalog.SourceAsset, Uri> {
            val uri = fixture.createMedia(bytes)
            return RegularCatalog.SourceAsset(UUID.randomUUID(), uri.toString(), sha256(bytes), bytes.size.toLong(),
                png16Srgb = RegularCatalog.Png16Srgb(3, 2)) to uri
        }

        fun inspect(vararg sources: RegularCatalog.SourceAsset): RegularCatalogBackupIo.Restore {
            val catalog = sources.fold(RegularCatalog.empty()) { current, source ->
                val added = current.importOriginal(source, UUID.randomUUID(), UUID.randomUUID(), "Proof source")
                (added as RegularCatalog.Update.Accepted).catalog
            }
            val output = ByteArrayOutputStream()
            RegularCatalogCodec.write(catalog, output)
            val archive = fixture.createMedia(output.toByteArray())
            return runBlocking { io.inspect(archive) }
        }

        val (declared16, png8Uri) = sourceFor(png(8, 37))
        val png8Link = inspect(declared16).links.single()
        assertNull(png8Link.uri)
        val depthFailure = assertThrows(RegularCatalogBackupIo.MissingSource::class.java) {
            runBlocking { io.relink(png8Link, png8Uri) }
        }
        assertEquals(declared16.id, depthFailure.sourceId)

        val (correct, png16Uri) = sourceFor(catalogSrgbPng16(32_768))
        val wrongSize = correct.copy(id = UUID.randomUUID(), png16Srgb = RegularCatalog.Png16Srgb(2, 2))
        val inspected = inspect(correct, wrongSize)
        assertEquals(png16Uri, inspected.links.single { it.source.id == correct.id }.uri)
        assertNull(inspected.links.single { it.source.id == wrongSize.id }.uri)
        // Supply both candidates to the final verifier. The URI and hash match, but only one crop is valid.
        val supplied = inspected.copy(links = inspected.links.map { link ->
            if (link.source.id == wrongSize.id) link.copy(uri = png16Uri, picked = true) else link
        })
        val sizeFailure = assertThrows(RegularCatalogBackupIo.MissingSource::class.java) {
            runBlocking { io.prepareRestore(RegularCatalog.empty(), supplied) }
        }
        assertEquals(wrongSize.id, sizeFailure.sourceId)
    }

    @Test fun actualXmpSidecarPreviewsAndTransfersOnlyMetadataWithSafeProviderAndOwnerCustody() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val originalBytes = png(8, 38)
            val source = fixture.createCatalogDownload("description-source", originalBytes)
            val otherBytes = png(8, 85)
            val other = fixture.createPrivateCatalogDocument("description-other.png", otherBytes)
            val out = fixture.createPrivateCatalogDocument("description-export.xmp", byteArrayOf())
            val interrupted = fixture.createPrivateCatalogDocument("description-interrupted.xmp", byteArrayOf())
            val sentinel = "Existing sidecar".toByteArray()
            val occupied = fixture.createCatalogDownload("description-occupied", sentinel, xmp = true)
            val localDescription = "Catalog note\nCafé by the pier"
            val localCredit = "Existing catalog credit"
            val photoshop = "http://ns.adobe.com/photoshop/1.0/"
            val sidecarDescription = "  Market & <morning> 山\nCafé by the quay  "
            val descriptionTag = "regular-catalog-description"
            val good = """<?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?>
                <a:xmpmeta xmlns:a="adobe:ns:meta/">
                <r:RDF xmlns:r="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <r:Description r:about="" xmlns:m="http://ns.adobe.com/xap/1.0/"
                    xmlns:d="http://purl.org/dc/elements/1.1/" xmlns:ex="http://ns.adobe.com/exif/1.0/"
                    xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/" xmlns:p="$photoshop"
                    m:Rating="4.0" p:Credit="">
                    <d:title><r:Alt><r:li xml:lang="x-default">Café &amp; 山</r:li>
                        <r:li xml:lang="es">Título alternativo</r:li></r:Alt></d:title>
                    <d:description><r:Alt><r:li xml:lang="x-default">  Market &amp; &lt;morning&gt; 山&#10;Café by the quay  </r:li>
                        <r:li xml:lang="es">Descripción alternativa</r:li></r:Alt></d:description>
                    <d:subject><r:Bag><r:li>Niño</r:li><r:li>東京</r:li></r:Bag></d:subject>
                    <ex:GPSLatitude>0</ex:GPSLatitude><crs:CropTop>0.9</crs:CropTop>
                </r:Description></r:RDF></a:xmpmeta><?xpacket end="w"?>""".trimIndent().toByteArray()
            val invalid = ("<!DOCTYPE a:xmpmeta SYSTEM \"urn:gz:test:blocked\">\n" + good.toString(Charsets.UTF_8))
                .toByteArray()
            val sidecar = fixture.createCatalogDownload("description-import", good, xmp = true)
            val unsafeSidecar = fixture.createCatalogDownload("description-unsafe", invalid, xmp = true)
            val targetAsset = RegularCatalog.SourceAsset(UUID.randomUUID(), source.toString(),
                sha256(originalBytes), originalBytes.size.toLong())
            val otherAsset = RegularCatalog.SourceAsset(UUID.randomUUID(), other.toString(),
                sha256(otherBytes), otherBytes.size.toLong())
            val targetId = UUID.randomUUID()
            val otherId = UUID.randomUUID()
            val photoEdits = EditDocument(grade = Grade(exposure = -.2f), crop = CropRatio.PORTRAIT,
                masks = listOf(LocalMask(centerX = .37f, exposure = -.19f)),
                privacy = listOf(PrivacyEdit(PrivacyKind.BLACK_BAR, centerX = .6f)))
            fun accept(update: RegularCatalog.Update) = (update as RegularCatalog.Update.Accepted).catalog
            fixture.changeCatalog { initial ->
                var current = accept(initial.importOriginal(targetAsset, targetId, UUID.randomUUID(), "Target photo", photoEdits))
                current = accept(current.importOriginal(otherAsset, otherId, UUID.randomUUID(), "Other photo"))
                current.updateItem(targetId, 1,
                    RegularCatalog.Metadata("Target photo", 2, RegularCatalog.Flag.PICKED, setOf("old"),
                        creditLine = localCredit))
            }
            val seed = requireNotNull(fixture.catalog().item(targetId))
            val untouched = requireNotNull(fixture.catalog().item(otherId))
            val pickers = PickerResults(expectedXmpName = "Café & 山.xmp")
            val upstream = context.contentResolver
            val interruptedWritableOpens = AtomicInteger()
            val unavailableReadback = AtomicReference<ByteArray>()
            val sidecarResolver = ContentResolver.wrap(object : ContentProvider() {
                override fun onCreate(): Boolean = true

                override fun openFile(uri: Uri, mode: String, signal: CancellationSignal?): ParcelFileDescriptor? {
                    val descriptor = upstream.openFileDescriptor(uri, mode, signal)
                    if (uri == interrupted && mode == "rw" && descriptor != null) {
                        interruptedWritableOpens.incrementAndGet()
                    }
                    return descriptor
                }

                override fun openAssetFile(uri: Uri, mode: String, signal: CancellationSignal?): AssetFileDescriptor? {
                    if (uri == interrupted && mode == "r" && interruptedWritableOpens.get() == 1 &&
                        unavailableReadback.get() == null) {
                        // The real FileProvider still owns the file and the write has reached it.
                        val written = fixture.read(uri)
                        if (written.isNotEmpty() && unavailableReadback.compareAndSet(null, written)) return null
                    }
                    return upstream.openAssetFileDescriptor(uri, mode, signal)
                }

                override fun openTypedAssetFile(
                    uri: Uri, mimeTypeFilter: String, opts: Bundle?, signal: CancellationSignal?
                ): AssetFileDescriptor? = upstream.openTypedAssetFileDescriptor(uri, mimeTypeFilter, opts, signal)

                override fun query(
                    uri: Uri, projection: Array<out String>?, selection: String?,
                    selectionArgs: Array<out String>?, sortOrder: String?
                ): Cursor? = upstream.query(uri, projection, selection, selectionArgs, sortOrder)

                override fun getType(uri: Uri): String? = upstream.getType(uri)
                override fun insert(uri: Uri, values: ContentValues?): Uri? = upstream.insert(uri, values)
                override fun update(uri: Uri, values: ContentValues?, selection: String?,
                    selectionArgs: Array<out String>?): Int = upstream.update(uri, values, selection, selectionArgs)
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
                    upstream.delete(uri, selection, selectionArgs)
            })

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, pickers, resolverOverride = sidecarResolver)
                openCatalog()
                select(targetId)
                panelAction(Tags.OPEN_EDITS)
                val opened = awaitNative(fixture) { it.uri == source }
                assertEquals(photoEdits, opened.document)
                tap("Golden")
                val dirty = awaitNative(fixture) { it.ownerId == opened.ownerId && it.document != opened.document }
                openCatalog()
                select(targetId)
                panelAction("regular-catalog-edit-details")
                compose.onNodeWithTag(descriptionTag).performScrollTo().performTextReplacement(localDescription)
                panelAction("regular-catalog-save-details")
                awaitText("Photo details saved.")
                val original = requireNotNull(fixture.catalog().item(targetId))
                assertEquals(seed.copy(version = seed.version + 1, metadata = seed.metadata.copy(description = localDescription)),
                    original)
                assertEquals(untouched, fixture.catalog().item(otherId))
                assertEquals(dirty, fixture.native())
                select(targetId)

                fun openXmp() = panelAction(Tags.XMP_SIDECAR)
                fun importXmp(uri: Uri?) {
                    panelAction(CatalogXmpTags.IMPORT)
                    deliver(pickers, ActivityResultContracts.OpenDocument::class.java, uri)
                }
                fun awaitPreview() {
                    awaitText("Title · Café & 山")
                    awaitText("Rating · 4 stars")
                    awaitText("Keywords · niño, 東京")
                    awaitText("Description · $sidecarDescription")
                    awaitText("Clear credit")
                }

                openXmp()
                importXmp(null)
                compose.onNodeWithTag(CatalogXmpTags.APPLY).assertDoesNotExist()
                importXmp(unsafeSidecar)
                awaitText("XMP document type declarations are unsupported.")
                compose.onNodeWithTag(CatalogXmpTags.APPLY).assertDoesNotExist()
                assertEquals(original, fixture.catalog().item(targetId))

                importXmp(sidecar)
                awaitPreview()
                panelAction(CatalogXmpTags.CANCEL)
                assertEquals(original, fixture.catalog().item(targetId))
                assertEquals(dirty, fixture.native())

                importXmp(sidecar)
                awaitPreview()
                fixture.changeCatalog { it.updateItem(targetId, original.version, original.metadata.copy(flag = RegularCatalog.Flag.REJECTED)) }
                panelAction(CatalogXmpTags.APPLY)
                awaitText("The catalog changed. Check the refreshed entries before trying again.")
                val external = requireNotNull(fixture.catalog().item(targetId))
                assertEquals(original.metadata.copy(flag = RegularCatalog.Flag.REJECTED), external.metadata)
                assertEquals(original.head, external.head)

                select(targetId)
                openXmp()
                importXmp(sidecar)
                awaitPreview()
                val credit = compose.onNodeWithTag("regular-catalog-xmp-field-credit").performScrollTo()
                credit.assertIsDisplayed().assertIsEnabled().assertIsOn().performTouchInput { click(center) }
                credit.assertIsOff()
                val apply = compose.onNodeWithTag(CatalogXmpTags.APPLY)
                val staleApply = requireNotNull(apply.assertIsDisplayed().assertIsEnabled()
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                credit.performTouchInput { click(center) }
                credit.assertIsOn().performTouchInput { click(center) }
                credit.assertIsOff()
                compose.runOnIdle { staleApply() }
                apply.assertIsDisplayed().assertIsEnabled()
                assertEquals(external, fixture.catalog().item(targetId))
                apply.performTouchInput { click(center) }
                awaitText("XMP metadata imported.")
                val imported = requireNotNull(fixture.catalog().item(targetId))
                assertEquals(RegularCatalog.Metadata("Café & 山", 4, RegularCatalog.Flag.REJECTED, setOf("niño", "東京"),
                    description = sidecarDescription, creditLine = localCredit), imported.metadata)
                assertEquals(external.version + 1, imported.version)
                assertEquals(external.copy(version = imported.version, metadata = imported.metadata), imported)
                assertEquals(untouched, fixture.catalog().item(otherId))
                assertEquals(dirty, fixture.native())

                select(targetId)
                openXmp()
                fun exportXmp(uri: Uri?) {
                    panelAction(CatalogXmpTags.EXPORT)
                    deliver(pickers, ActivityResultContracts.CreateDocument::class.java, uri)
                }
                exportXmp(source)
                awaitText("Choose a new, empty document for the XMP sidecar.")
                exportXmp(occupied)
                awaitText("Choose a new, empty document for the XMP sidecar.")

                val catalogBeforeExport = fixture.catalog().dehydrate()
                assertTrue(fixture.read(interrupted).isEmpty())
                exportXmp(interrupted)
                awaitText("XMP output could not be verified. Choose a new file to retry.")
                compose.onNodeWithText("XMP sidecar verified.").assertDoesNotExist()
                val unverifiedBytes = requireNotNull(unavailableReadback.get())
                assertEquals(1, interruptedWritableOpens.get())
                assertArrayEquals(unverifiedBytes, fixture.read(interrupted))
                assertArrayEquals(originalBytes, fixture.read(source))
                assertArrayEquals(otherBytes, fixture.read(other))
                assertEquals(catalogBeforeExport, fixture.catalog().dehydrate())
                assertEquals(dirty, fixture.native())

                exportXmp(interrupted)
                awaitText("Choose a new, empty document for the XMP sidecar.")
                assertEquals(1, interruptedWritableOpens.get())
                assertArrayEquals(unverifiedBytes, fixture.read(interrupted))
                assertTrue(fixture.read(out).isEmpty())
                exportXmp(out)
                awaitText("XMP sidecar verified.")
                val exported = fixture.read(out)
                assertArrayEquals(unverifiedBytes, fixture.read(interrupted))
                assertArrayEquals(unverifiedBytes, exported)
                assertEquals(catalogBeforeExport, fixture.catalog().dehydrate())
                val document = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
                    .newDocumentBuilder().parse(exported.inputStream())
                val rdf = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                val dc = "http://purl.org/dc/elements/1.1/"
                assertEquals("4", document.getElementsByTagNameNS("http://ns.adobe.com/xap/1.0/", "Rating").item(0).textContent)
                assertEquals("Café & 山", document.getElementsByTagNameNS(dc, "title").item(0).textContent.trim())
                val exportedCredit = document.getElementsByTagNameNS(photoshop, "Credit")
                assertEquals(1, exportedCredit.length)
                assertEquals(localCredit, exportedCredit.item(0).textContent)
                val description = document.getElementsByTagNameNS(dc, "description").item(0) as org.w3c.dom.Element
                val alternatives = description.getElementsByTagNameNS(rdf, "li")
                assertEquals(1, alternatives.length)
                val default = alternatives.item(0) as org.w3c.dom.Element
                assertEquals("x-default", default.getAttributeNS("http://www.w3.org/XML/1998/namespace", "lang"))
                assertEquals(sidecarDescription, default.textContent)
                val subjects = document.getElementsByTagNameNS(dc, "subject").item(0) as org.w3c.dom.Element
                val tags = subjects.getElementsByTagNameNS(rdf, "li")
                assertEquals(listOf("niño", "東京"), (0 until tags.length).map { tags.item(it).textContent })
                val exportedText = exported.toString(Charsets.UTF_8)
                for (privateValue in listOf(source.toString(), targetAsset.sha256, "GPSLatitude", "CropTop", "REJECTED"))
                    assertFalse(exportedText.contains(privateValue))
                assertArrayEquals(originalBytes, fixture.read(source))
                assertArrayEquals(otherBytes, fixture.read(other))
                assertArrayEquals(good, fixture.read(sidecar))
                assertArrayEquals(invalid, fixture.read(unsafeSidecar))
                assertArrayEquals(sentinel, fixture.read(occupied))
                assertEquals(imported, fixture.catalog().item(targetId))
                assertEquals(dirty, fixture.native())

                host.recreate()
                mount(host, fixture, PickerResults())
                openCatalog()
                select(targetId)
                panelAction("regular-catalog-edit-details")
                val reopenedDescription = compose.onNodeWithTag(descriptionTag).performScrollTo()
                assertEquals(sidecarDescription,
                    reopenedDescription.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                val reopenedCredit = compose.onNodeWithTag("regular-catalog-credit").performScrollTo()
                assertEquals(localCredit, reopenedCredit.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                assertEquals(imported, fixture.catalog().item(targetId))
                assertEquals(untouched, fixture.catalog().item(otherId))
                assertEquals(dirty, fixture.native())
            }
        }
    }

    @Test fun catalogCreditEditsReopenAndRoundTripAsKeepReplaceOrClearWithoutChangingThePhoto() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val providerRoot = File(context.filesDir, "collage-package-sources-v1")
            check(providerRoot.mkdirs() || providerRoot.isDirectory)
            val folder = Files.createTempDirectory(providerRoot.toPath(), "gz-catalog-credit-").toFile()
            fun owned(name: String, bytes: ByteArray): Uri =
                FileProvider.getUriForFile(context, "${context.packageName}.nativework",
                    File(folder, name).apply { writeBytes(bytes) })

            try {
                val title = "Credit target"
                val creditTag = "regular-catalog-credit"
                val headlineTag = "regular-catalog-headline"
                val authoredHeadline = "First café headline 山"
                val sidecarHeadline = "Harbor & <morning> 山"
                val authored = "Café & Co. 山"
                val imported = "Studio & <press> 山"
                val photoshop = "http://ns.adobe.com/photoshop/1.0/"
                fun packet(attributes: String = "", body: String = "") = """
                    <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                        xmlns:xmp="http://ns.adobe.com/xap/1.0/" xmlns:ps="$photoshop">
                        <rdf:Description rdf:about="" $attributes>$body</rdf:Description>
                    </rdf:RDF>
                """.trimIndent().toByteArray()

                val sourceBytes = png(8, 46)
                val source = fixture.createCatalogDownload("credit-source", sourceBytes)
                val keepBytes = packet(attributes = "xmp:Rating=\"3\"")
                val replaceBytes = packet(body = "<ps:Credit>Studio &amp; &lt;press&gt; 山</ps:Credit>" +
                    "<ps:Headline>Harbor &amp; &lt;morning&gt; 山</ps:Headline>")
                val clearBytes = packet(attributes = "ps:Credit=\"\" ps:Headline=\"\"")
                val duplicateHeadline = packet(attributes = "ps:Headline=\"First\"",
                    body = "<ps:Headline>Second</ps:Headline>")
                assertThrows(RegularCatalogXmp.Malformed::class.java) {
                    RegularCatalogXmp.read(duplicateHeadline.inputStream())
                }
                assertThrows(RegularCatalogXmp.Malformed::class.java) {
                    RegularCatalogXmp.read(packet(body = "<ps:Headline>${"山".repeat(86)}</ps:Headline>").inputStream())
                }
                val keep = owned("keep.xmp", keepBytes)
                val replace = owned("replace.xmp", replaceBytes)
                val clear = owned("clear.xmp", clearBytes)
                val presentOutput = owned("export-credit.xmp", byteArrayOf())
                val clearOutput = owned("export-clear.xmp", byteArrayOf())
                val asset = RegularCatalog.SourceAsset(UUID.randomUUID(), source.toString(),
                    sha256(sourceBytes), sourceBytes.size.toLong())
                val itemId = UUID.randomUUID()
                val edits = EditDocument(grade = Grade(exposure = -.25f))
                fixture.changeCatalog { it.importOriginal(asset, itemId, UUID.randomUUID(), title, edits) }
                val initial = requireNotNull(fixture.catalog().item(itemId))
                assertNull(initial.metadata.creditLine)
                assertNull(initial.metadata.headline)

                fun retainedClick(tag: String): () -> Boolean {
                    val button = compose.onNodeWithTag(tag)
                    if (!button.isDisplayed()) button.performScrollTo()
                    return requireNotNull(button.assertIsDisplayed().assertIsEnabled()
                        .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                }

                ActivityScenario.launch(MainActivity::class.java).use { host ->
                    mount(host, fixture, PickerResults())
                    openCatalog()
                    select(itemId)
                    panelAction(Tags.OPEN_EDITS)
                    val working = awaitNative(fixture) {
                        it.uri == source && it.document == edits && it.sourceId == "regular-catalog:" + asset.id
                    }
                    openCatalog()
                    select(itemId)
                    val iptcBehindDetails = retainedClick(Tags.IPTC_ORIGINAL)
                    panelAction("regular-catalog-edit-details")
                    val headlineInput = compose.onNodeWithTag(headlineTag).performScrollTo()
                    headlineInput.performTextReplacement(authoredHeadline)
                    val creditInput = compose.onNodeWithTag(creditTag).performScrollTo()
                    creditInput.performTextReplacement(authored)
                    compose.runOnIdle { iptcBehindDetails() }
                    compose.onNodeWithText("IPTC from original JPEG").assertDoesNotExist()
                    assertEquals(authored, creditInput.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                    panelAction("regular-catalog-save-details")
                    awaitText("Photo details saved.")
                    val authoredItem = initial.copy(version = initial.version + 1,
                        metadata = initial.metadata.copy(creditLine = authored, headline = authoredHeadline))
                    assertEquals(authoredItem, fixture.catalog().item(itemId))
                    assertEquals(working, fixture.native())

                    host.recreate()
                    val pickers = PickerResults(expectedXmpName = "$title.xmp")
                    mount(host, fixture, pickers)
                    val canvas = "Photo editing canvas. Tap to hide or show tools."
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithContentDescription(canvas).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithContentDescription(canvas).assertIsDisplayed()
                    assertEquals(working, awaitNative(fixture) { it.ownerId == working.ownerId && it.uri == source })
                    openCatalog()
                    select(itemId)
                    panelAction("regular-catalog-edit-details")
                    val reopenedHeadline = compose.onNodeWithTag(headlineTag).performScrollTo()
                    assertEquals(authoredHeadline,
                        reopenedHeadline.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                    val reopened = compose.onNodeWithTag(creditTag).performScrollTo()
                    assertEquals(authored, reopened.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                    compose.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog())).performClick()

                    val iptcBehindBackup = retainedClick(Tags.IPTC_ORIGINAL)
                    val iptcButton = compose.onNodeWithTag(Tags.IPTC_ORIGINAL)
                    val iptcNodeId = iptcButton.fetchSemanticsNode().id
                    compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.BACKUP)
                    assertEquals(iptcNodeId, iptcButton.fetchSemanticsNode().id)
                    compose.onNodeWithTag(Tags.BACKUP).assertIsDisplayed().assertIsEnabled()
                        .performTouchInput { click() }
                    awaitText("Catalog backup")
                    compose.runOnIdle { iptcBehindBackup() }
                    compose.onNodeWithText("Catalog backup").assertIsDisplayed()
                    compose.onNodeWithText("IPTC from original JPEG").assertDoesNotExist()
                    panelAction(CatalogBackupTags.CLOSE)
                    assertEquals(authoredItem, fixture.catalog().item(itemId))

                    fun openXmp() {
                        select(itemId)
                        panelAction(Tags.XMP_SIDECAR)
                    }
                    fun importXmp(uri: Uri) {
                        panelAction(CatalogXmpTags.IMPORT)
                        deliver(pickers, ActivityResultContracts.OpenDocument::class.java, uri)
                    }
                    fun applyXmp() {
                        panelAction(CatalogXmpTags.APPLY)
                        awaitText("XMP metadata imported.")
                    }
                    fun exportMetadata(destination: Uri, expectedCredit: String, expectedHeadline: String) {
                        panelAction(CatalogXmpTags.EXPORT)
                        deliver(pickers, ActivityResultContracts.CreateDocument::class.java, destination)
                        awaitText("XMP sidecar verified.")
                        val bytes = fixture.read(destination)
                        val packet = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
                            .newDocumentBuilder().parse(bytes.inputStream())
                        val credit = packet.getElementsByTagNameNS(photoshop, "Credit")
                        assertEquals(1, credit.length)
                        assertEquals(expectedCredit, credit.item(0).textContent)
                        val headline = packet.getElementsByTagNameNS(photoshop, "Headline")
                        assertEquals(1, headline.length)
                        assertEquals(expectedHeadline, headline.item(0).textContent)
                        val decoded = RegularCatalogXmp.read(bytes.inputStream())
                        assertEquals(expectedCredit, decoded.creditLine)
                        assertEquals(expectedHeadline, decoded.headline)
                    }

                    val iptcWhileXmpOpens = retainedClick(Tags.IPTC_ORIGINAL)
                    panelAction(Tags.XMP_SIDECAR)
                    importXmp(keep)
                    awaitText("Rating · 3 stars")
                    val rating = compose.onNodeWithTag("regular-catalog-xmp-field-rating")
                    rating.assertIsOn().performTouchInput { click() }.assertIsOff()
                    compose.runOnIdle { iptcWhileXmpOpens() }
                    compose.onNodeWithText("XMP sidecar").assertIsDisplayed()
                    compose.onNodeWithText("Rating · 3 stars").assertIsDisplayed()
                    rating.assertIsOff()
                    compose.onNodeWithTag(CatalogXmpTags.APPLY).assertIsNotEnabled()
                    rating.performTouchInput { click() }.assertIsOn()
                    compose.onNodeWithText("Clear credit").assertDoesNotExist()
                    compose.onNodeWithText("Clear headline").assertDoesNotExist()
                    assertEquals(authoredItem, fixture.catalog().item(itemId))
                    applyXmp()
                    val keptItem = authoredItem.copy(version = authoredItem.version + 1,
                        metadata = authoredItem.metadata.copy(rating = 3))
                    assertEquals(keptItem, fixture.catalog().item(itemId))

                    openXmp()
                    importXmp(replace)
                    awaitText("Credit · $imported")
                    awaitText("Headline · $sidecarHeadline")
                    assertEquals(keptItem, fixture.catalog().item(itemId))
                    applyXmp()
                    val importedItem = keptItem.copy(version = keptItem.version + 1,
                        metadata = keptItem.metadata.copy(creditLine = imported, headline = sidecarHeadline))
                    assertEquals(importedItem, fixture.catalog().item(itemId))

                    openXmp()
                    exportMetadata(presentOutput, imported, sidecarHeadline)
                    importXmp(clear)
                    awaitText("Clear credit")
                    awaitText("Clear headline")
                    panelAction(CatalogXmpTags.CANCEL)
                    assertEquals(importedItem, fixture.catalog().item(itemId))
                    importXmp(clear)
                    awaitText("Clear credit")
                    awaitText("Clear headline")
                    applyXmp()
                    val clearedItem = importedItem.copy(version = importedItem.version + 1,
                        metadata = importedItem.metadata.copy(creditLine = "", headline = ""))
                    assertEquals(clearedItem, fixture.catalog().item(itemId))
                    openXmp()
                    exportMetadata(clearOutput, "", "")
                    assertEquals(clearedItem, fixture.catalog().item(itemId))
                    assertEquals(working, fixture.native())
                    assertArrayEquals(sourceBytes, fixture.read(source))
                    assertArrayEquals(keepBytes, fixture.read(keep))
                    assertArrayEquals(replaceBytes, fixture.read(replace))
                    assertArrayEquals(clearBytes, fixture.read(clear))
                }

                val caption = "Café at the pier\nMorning light 山"
                val credit = "Café wire 山"
                val iptcHeadline = "Pier arrivals 山"
                val iptcTitle = "Café contact sheet 山"
                val keywords = listOf("Rail Bridge", "Cafe\u0301 Pier", "RAIL BRIDGE", "港 朝")
                    .map { it.encodeToByteArray() }
                val importedKeywords = setOf("cafe\u0301 pier", "rail bridge", "港 朝")
                val keywordText = "cafe\u0301 pier, rail bridge, 港 朝"
                val byLines = listOf("Zélie 山", "Ana Finch")
                val copyright = "© Pier Collective"
                val rightsOnly = RegularJpegIptc.read(classicIptcJpeg(byLines = byLines,
                    copyrights = listOf(copyright)).inputStream())
                assertEquals(RegularJpegIptc.Inspection(RegularCatalogXmp.Patch(name = null, rating = null,
                    tags = null, copyrightNotice = copyright, creators = byLines)), rightsOnly)
                for (malformed in listOf(
                    classicIptcJpeg(byLines = listOf("x".repeat(33))),
                    classicIptcJpeg(byLines = listOf("Ana Finch", "Ana Finch")),
                    classicIptcJpeg(copyrights = listOf("x".repeat(129))),
                    classicIptcJpeg(copyrights = listOf(copyright, "Other copyright"))
                )) {
                    assertThrows(RegularJpegIptc.Malformed::class.java) {
                        RegularJpegIptc.read(malformed.inputStream())
                    }
                }
                val maximumTitle = "é".repeat(32)
                val titleOnly = RegularJpegIptc.read(classicIptcJpeg(
                    objectNames = listOf(maximumTitle.encodeToByteArray())).inputStream())
                assertEquals(maximumTitle, titleOnly.patch?.name)
                val blankTitle = RegularJpegIptc.read(classicIptcJpeg(
                    objectNames = listOf("   ".encodeToByteArray())).inputStream())
                assertNull(blankTitle.patch)
                val malformedTitles = listOf(
                    listOf("é".repeat(33).encodeToByteArray()),
                    listOf("One".encodeToByteArray(), "Two".encodeToByteArray()),
                    listOf(byteArrayOf(0xc3.toByte(), 0x28)),
                    listOf("Line\nBreak".encodeToByteArray())
                )
                for (malformed in malformedTitles) {
                    assertThrows(RegularJpegIptc.Malformed::class.java) {
                        RegularJpegIptc.read(classicIptcJpeg(objectNames = malformed).inputStream())
                    }
                }
                val keywordsOnly = RegularJpegIptc.read(classicIptcJpeg(keywords = keywords).inputStream())
                assertEquals(RegularJpegIptc.Inspection(
                    RegularCatalogXmp.Patch(name = null, rating = null, tags = importedKeywords)), keywordsOnly)
                val invalidKeywordLists = listOf(
                    (0..RegularCatalog.MAX_TAGS_PER_ITEM).map { "Tag $it".encodeToByteArray() },
                    listOf(ByteArray(65) { 'x'.code.toByte() }),
                    listOf(byteArrayOf(0xc3.toByte(), 0x28)),
                    listOf("x".repeat(RegularCatalog.MAX_TAG_CHARS + 1).encodeToByteArray())
                )
                for (invalid in invalidKeywordLists) {
                    val jpegWithInvalidKeywords = classicIptcJpeg(caption, credit, iptcHeadline, keywords = invalid)
                    val inspection = RegularJpegIptc.read(jpegWithInvalidKeywords.inputStream())
                    assertEquals(RegularJpegIptc.Inspection(
                        RegularCatalogXmp.Patch(name = null, rating = null, tags = null,
                            description = caption, creditLine = credit, headline = iptcHeadline),
                        keywordsUnavailable = true), inspection)
                }
                val jpegBytes = classicIptcJpeg(caption.replace("\n", "\r\n"), credit, iptcHeadline,
                    keywords = keywords, objectNames = listOf(iptcTitle.encodeToByteArray()))
                val jpeg = owned("classic-iptc.jpg", jpegBytes)
                val priorPhoto = requireNotNull(fixture.native())
                val priorItem = requireNotNull(fixture.catalog().item(itemId))
                val ambiguous = classicIptcJpeg(caption, credit, iptcHeadline, repeatedCredit = true)
                assertThrows(RegularJpegIptc.Malformed::class.java) {
                    RegularJpegIptc.read(ambiguous.inputStream())
                }

                ActivityScenario.launch(MainActivity::class.java).use { host ->
                    val pickers = PickerResults()
                    mount(host, fixture, pickers)
                    assertEquals(priorPhoto, awaitNative(fixture) { it.ownerId == priorPhoto.ownerId })
                    openCatalog()

                    fun touch(tag: String) {
                        val action = compose.onNodeWithTag(tag)
                        if (!action.isDisplayed()) action.performScrollTo()
                        action.assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
                    }
                    compose.onNodeWithTag(Tags.LIST).performScrollToKey("import")
                    touch(Tags.IMPORT)
                    deliver(pickers, ActivityResultContracts.OpenDocument::class.java, jpeg)
                    awaitText("Photo added to the catalog.")
                    val catalog = fixture.catalog()
                    val neutral = catalog.query().single { catalog.sourceAsset(it.sourceAssetId)?.uri == jpeg.toString() }
                    assertEquals("classic-iptc", neutral.metadata.name)
                    assertEquals(EditDocument(), neutral.head.document())
                    assertEquals("", neutral.metadata.description)
                    assertNull(neutral.metadata.creditLine)
                    assertNull(neutral.metadata.headline)
                    assertTrue(neutral.metadata.tags.isEmpty())
                    val jpegAsset = requireNotNull(catalog.sourceAsset(neutral.sourceAssetId))
                    assertEquals(sha256(jpegBytes), jpegAsset.sha256)
                    assertEquals(jpegBytes.size.toLong(), jpegAsset.byteLength)
                    select(neutral.id)
                    val retiredExif = retainedClick(Tags.EXIF_ORIGINAL)
                    val retiredIptc = retainedClick(Tags.IPTC_ORIGINAL)
                    select(itemId)
                    select(neutral.id)
                    compose.runOnIdle { retiredExif(); retiredIptc() }
                    compose.onNodeWithText("Original JPEG EXIF").assertDoesNotExist()
                    compose.onNodeWithText("IPTC from original JPEG").assertDoesNotExist()

                    touch(Tags.EXIF_ORIGINAL)
                    awaitText("Camera maker · GZ Fixture")
                    awaitText("Orientation · 90° clockwise")
                    compose.onNodeWithText("Close details", substring = false).performClick()
                    val changedOriginal = jpegBytes.copyOf().apply {
                        this[lastIndex - 2] = (this[lastIndex - 2].toInt() xor 1).toByte()
                    }
                    try {
                        fixture.replace(jpeg, changedOriginal)
                        touch(Tags.EXIF_ORIGINAL)
                        awaitText("The catalog original changed or its JPEG EXIF could not be read.")
                        compose.onNodeWithText("Camera maker · GZ Fixture").assertDoesNotExist()
                        compose.onNodeWithText("Close details", substring = false).performClick()
                        assertEquals(neutral, fixture.catalog().item(neutral.id))
                        assertEquals(priorPhoto, fixture.native())
                        assertArrayEquals(changedOriginal, fixture.read(jpeg))
                    } finally {
                        fixture.replace(jpeg, jpegBytes)
                    }

                    val keywordField = "regular-catalog-xmp-field-keywords"
                    val titleField = "regular-catalog-xmp-field-title"
                    fun previewIptc() {
                        touch(Tags.IPTC_ORIGINAL)
                        awaitText("IPTC from original JPEG")
                        awaitText("Title · $iptcTitle")
                        awaitText("Description · $caption")
                        awaitText("Credit · $credit")
                        awaitText("Headline · $iptcHeadline")
                        awaitText("Keywords · $keywordText")
                        assertEquals(neutral, fixture.catalog().item(neutral.id))
                    }

                    previewIptc()
                    val retiredCancel = retainedClick(CatalogXmpTags.CANCEL)
                    touch(CatalogXmpTags.CANCEL)
                    assertEquals(neutral, fixture.catalog().item(neutral.id))

                    previewIptc()
                    compose.runOnIdle { retiredCancel() }
                    compose.onNodeWithText("Description · $caption").assertIsDisplayed()
                    try {
                        val replacement = jpegBytes.copyOf().apply {
                            this[lastIndex - 2] = (this[lastIndex - 2].toInt() xor 1).toByte()
                        }
                        fixture.replace(jpeg, replacement)
                        touch(CatalogXmpTags.APPLY)
                        awaitText("The catalog original changed or became unavailable.")
                        assertEquals(neutral, fixture.catalog().item(neutral.id))
                        assertArrayEquals(replacement, fixture.read(jpeg))
                    } finally {
                        fixture.replace(jpeg, jpegBytes)
                    }
                    touch(CatalogXmpTags.CANCEL)

                    previewIptc()
                    val creditField = compose.onNodeWithTag("regular-catalog-xmp-field-credit")
                    creditField.assertIsOn()
                    touch("regular-catalog-xmp-field-credit")
                    creditField.assertIsOff()
                    compose.onNodeWithTag(keywordField).assertIsOn()
                    touch(keywordField)
                    compose.onNodeWithTag(keywordField).assertIsOff()
                    compose.onNodeWithTag(titleField).assertIsOn()
                    touch(titleField)
                    compose.onNodeWithTag(titleField).assertIsOff()
                    touch(CatalogXmpTags.APPLY)
                    awaitText("IPTC metadata imported.")
                    val withCaption = neutral.copy(version = neutral.version + 1,
                        metadata = neutral.metadata.copy(description = caption, headline = iptcHeadline))
                    assertEquals(withCaption, fixture.catalog().item(neutral.id))

                    touch(Tags.IPTC_ORIGINAL)
                    awaitText("Credit · $credit")
                    touch(keywordField)
                    val withBoth = withCaption.copy(version = withCaption.version + 1,
                        metadata = withCaption.metadata.copy(name = iptcTitle, creditLine = credit))
                    touch(CatalogXmpTags.APPLY)
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithText("IPTC from original JPEG").fetchSemanticsNodes().isEmpty() &&
                            fixture.catalog().item(neutral.id) == withBoth &&
                            compose.onAllNodesWithText("IPTC metadata imported.").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithText("IPTC metadata imported.").assertIsDisplayed()
                    assertEquals(withBoth, fixture.catalog().item(neutral.id))
                    assertEquals(priorItem, fixture.catalog().item(itemId))
                    assertEquals(priorPhoto, fixture.native())
                    assertArrayEquals(jpegBytes, fixture.read(jpeg))

                    select(neutral.id)
                    touch(Tags.COPY)
                    val copyName = "IPTC print copy"
                    compose.onNodeWithTag(Tags.NAME).performScrollTo().performTextReplacement(copyName)
                    touch(Tags.SUBMIT_NAME)
                    awaitText("Virtual copy created.")
                    val copy = fixture.catalog().query().single {
                        it.origin == RegularCatalog.ItemOrigin.VirtualCopy(neutral.id)
                    }
                    assertEquals(copyName, copy.metadata.name)
                    assertEquals(jpegAsset.id, copy.sourceAssetId)
                    assertNotEquals(neutral.head.id, copy.head.id)
                    select(copy.id)
                    touch("regular-catalog-edit-details")
                    compose.onNodeWithTag("regular-catalog-tags").performScrollTo().performTextReplacement("Press proof")
                    touch("regular-catalog-save-details")
                    awaitText("Photo details saved.")
                    val beforeKeywords = copy.copy(version = copy.version + 1,
                        metadata = copy.metadata.copy(tags = setOf("press proof")))
                    assertEquals(beforeKeywords, fixture.catalog().item(copy.id))

                    touch(Tags.IPTC_ORIGINAL)
                    awaitText("Replace keywords · $keywordText")
                    compose.onNodeWithTag(keywordField).assertIsOff()
                    assertEquals(beforeKeywords, fixture.catalog().item(copy.id))
                    compose.onNodeWithTag(titleField).assertIsOn()
                    touch(titleField)
                    compose.onNodeWithTag(titleField).assertIsOff()
                    touch(keywordField)
                    compose.onNodeWithTag(keywordField).assertIsOn()
                    touch(CatalogXmpTags.APPLY)
                    val importedCopy = beforeKeywords.copy(version = beforeKeywords.version + 1,
                        metadata = beforeKeywords.metadata.copy(tags = importedKeywords))
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithText("IPTC from original JPEG").fetchSemanticsNodes().isEmpty() &&
                            fixture.catalog().item(copy.id) == importedCopy
                    }

                    host.recreate()
                    mount(host, fixture, PickerResults())
                    openCatalog()
                    val list = compose.onNodeWithTag(Tags.LIST)
                    list.performScrollToKey("metadata-filters")
                    touch("regular-catalog-metadata-filter")
                    compose.onNodeWithTag("regular-catalog-search").performScrollTo().performTextReplacement("CAFÉ PIER")
                    touch("regular-catalog-apply-filters")
                    select(copy.id)
                    val indexForKey = list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
                    assertEquals(-1, indexForKey(Tags.item(neutral.id)))
                    assertEquals(-1, indexForKey(Tags.item(itemId)))
                    val reopened = fixture.catalog()
                    assertEquals(importedCopy, reopened.item(copy.id))
                    assertEquals(withBoth, reopened.item(neutral.id))
                    assertEquals(priorItem, reopened.item(itemId))
                    assertEquals(jpegAsset, reopened.sourceAsset(jpegAsset.id))
                    assertEquals(priorPhoto, fixture.native())
                    assertArrayEquals(jpegBytes, fixture.read(jpeg))
                }
            } finally {
                folder.deleteRecursively()
            }
        }
    }


    @Test fun originalJpegXmpIsReviewedAndRecheckedBeforeUpdatingOnlyTheSelectedCatalogItem() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val original = classicIptcJpeg(caption = "Original IPTC caption", credit = "Original IPTC credit")
            val jpeg = fixture.createPrivateCatalogDocument("catalog-xmp.jpg", original)
            val siblingBytes = png(8, 61)
            val siblingUri = fixture.createCatalogDownload("xmp-sibling", siblingBytes)
            val siblingSource = RegularCatalog.SourceAsset(UUID.randomUUID(), siblingUri.toString(),
                sha256(siblingBytes), siblingBytes.size.toLong())
            val siblingId = UUID.randomUUID()
            val siblingRecipe = EditDocument(grade = Grade(exposure = -.25f))
            fixture.changeCatalog {
                it.importOriginal(siblingSource, siblingId, UUID.randomUUID(), "Separate photo", siblingRecipe)
            }
            val sibling = requireNotNull(fixture.catalog().item(siblingId))
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                val pickers = PickerResults()
                mount(host, fixture, pickers)
                openCatalog()
                select(siblingId)
                panelAction(Tags.OPEN_EDITS)
                val working = awaitNative(fixture) {
                    it.uri == siblingUri && it.document == siblingRecipe
                }
                openCatalog()
                compose.onNodeWithTag(Tags.LIST).performScrollToKey("import")
                panelAction(Tags.IMPORT)
                deliver(pickers, ActivityResultContracts.OpenDocument::class.java, jpeg)
                awaitText("Photo added to the catalog.")
                val catalog = fixture.catalog()
                val item = catalog.query().single { catalog.sourceAsset(it.sourceAssetId)?.uri == jpeg.toString() }
                val source = requireNotNull(catalog.sourceAsset(item.sourceAssetId))
                assertEquals(sha256(original), source.sha256)
                assertNull(item.metadata.creditLine)
                assertEquals("", item.metadata.description)

                select(item.id)
                val originalXmp = compose.onNodeWithTag(Tags.XMP_ORIGINAL)
                if (!originalXmp.isDisplayed()) originalXmp.performScrollTo()
                val retiredOpen: () -> Boolean = requireNotNull(originalXmp.assertIsDisplayed().assertIsEnabled()
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                select(siblingId)
                select(item.id)
                compose.runOnIdle { retiredOpen() }
                compose.onNodeWithText("XMP from original JPEG", substring = false).assertDoesNotExist()

                fun previewXmp() {
                    val action = compose.onNodeWithTag(Tags.XMP_ORIGINAL)
                    if (!action.isDisplayed()) action.performScrollTo()
                    action.assertIsEnabled().performTouchInput { click() }
                    awaitText("XMP from original JPEG")
                    awaitText("Credit · Different embedded XMP credit")
                    compose.onNodeWithText("Credit · Original IPTC credit").assertDoesNotExist()
                    assertEquals(item, fixture.catalog().item(item.id))
                }

                previewXmp()
                panelAction(CatalogXmpTags.CANCEL)
                assertEquals(item, fixture.catalog().item(item.id))

                previewXmp()
                val changed = original.copyOf().apply {
                    this[lastIndex - 2] = (this[lastIndex - 2].toInt() xor 1).toByte()
                }
                try {
                    fixture.replace(jpeg, changed)
                    panelAction(CatalogXmpTags.APPLY)
                    awaitText("The catalog original changed or became unavailable.")
                    assertEquals(item, fixture.catalog().item(item.id))
                    assertArrayEquals(changed, fixture.read(jpeg))
                } finally {
                    fixture.replace(jpeg, original)
                }
                panelAction(CatalogXmpTags.CANCEL)

                previewXmp()
                panelAction(CatalogXmpTags.APPLY)
                awaitText("Original XMP metadata imported.")
                val imported = item.copy(version = item.version + 1,
                    metadata = item.metadata.copy(creditLine = "Different embedded XMP credit"))
                assertEquals(imported, fixture.catalog().item(item.id))
                assertEquals(working, fixture.native())

                host.recreate()
                mount(host, fixture, PickerResults())
                openCatalog()
                select(item.id)
                val reopened = fixture.catalog()
                assertEquals(imported, reopened.item(item.id))
                assertEquals(source, reopened.sourceAsset(source.id))
                assertEquals(sibling, reopened.item(siblingId))
                assertEquals(working, fixture.native())
                assertArrayEquals(original, fixture.read(jpeg))
                assertArrayEquals(siblingBytes, fixture.read(siblingUri))
            }
        }
    }

    @Test fun originalDngExifReadsTheVerifiedCameraMakerWithoutChangingCatalogEdits() =
        verifyNativeOriginalExif(dng = true)

    @Test fun originalTiffExifReadsTheVerifiedArtistWithoutChangingCatalogEdits() =
        verifyNativeOriginalExif(dng = false)

    private fun verifyNativeOriginalExif(dng: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val label = if (dng) "RAW" else "TIFF"
        val field = if (dng) "Camera maker" else "Artist"
        val value = if (dng) "Bay Lens Works" else "Studio TIFF artist"
        val packet = (value + "\u0000").toByteArray(Charsets.US_ASCII)
        val pixels = if (dng) RegularDngTestBytes.linearRaw() else catalogSrgbTiff16(.5f)
        val bytes = catalogTiffWithMetadata(packet, if (dng) 271 else 315, pixels, fieldType = 2)
        val changed = bytes.copyOf().apply { this[size - packet.size] = 'X'.code.toByte() }
        Fixture(context).use { fixture ->
            val uri = if (dng) fixture.createPrivateCatalogDocument("catalog-exif.dng", bytes)
                else fixture.createCatalogDownload("catalog-exif", bytes, extension = "tiff", mime = "image/tiff")
            val picker = PickerResults(expectBayerDng = dng)
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, picker)
                openCatalog()
                val importTag = if (dng) Tags.IMPORT_DNG else Tags.IMPORT
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(if (dng) Tags.IMPORT_DNG else "import")
                panelAction(importTag)
                deliver(picker, ActivityResultContracts.OpenDocument::class.java, uri)
                awaitText("Photo added to the catalog.")
                val catalog = fixture.catalog()
                val item = catalog.query().single()
                val source = requireNotNull(catalog.sourceAsset(item.sourceAssetId))
                assertEquals(uri.toString(), source.uri)
                assertEquals(if (dng) RegularPrecisionFormat.DNG else RegularPrecisionFormat.TIFF16,
                    source.precisionFormat)
                assertEquals(sha256(bytes), source.sha256)

                select(item.id)
                panelAction(Tags.EXIF_ORIGINAL)
                awaitText("Original $label EXIF")
                awaitText("$field · $value")
                tap("Close details")
                assertEquals(item, fixture.catalog().item(item.id))
                assertArrayEquals(bytes, fixture.read(uri))

                try {
                    fixture.replace(uri, changed)
                    panelAction(Tags.EXIF_ORIGINAL)
                    awaitText("The catalog original changed or its $label EXIF could not be read.")
                    compose.onNodeWithText("$field · $value").assertDoesNotExist()
                    tap("Close details")
                    assertArrayEquals(changed, fixture.read(uri))
                    val retained = fixture.catalog()
                    assertEquals(item, retained.item(item.id))
                    assertEquals(source, retained.sourceAsset(item.sourceAssetId))
                } finally {
                    fixture.replace(uri, bytes)
                }
            }
            assertArrayEquals(bytes, fixture.read(uri))
        }
    }

    @Test fun originalPngExifRetainsTheExactCatalogSourceAndNativePixels() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val artist = "PNG archive artist"
        val tag = (artist + "\u0000").toByteArray(Charsets.US_ASCII)
        val exif = ByteBuffer.allocate(26 + tag.size).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x4949).putShort(42).putInt(8).putShort(1)
            .putShort(315).putShort(2).putInt(tag.size).putInt(26).putInt(0).put(tag).array()
        val pixels = catalogSrgbPng16(32_766)
        val original = catalogSrgbPng16(32_766, exif = exif)
        Fixture(context).use { fixture ->
            val source = fixture.createCatalogDownload("png-exif", original)
            val output = fixture.createMedia(byteArrayOf(1, 2, 3))
            val pickers = PickerResults(expectedPhotoExportTitle = "GZEditorPro_16bit.png")
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, pickers)
                openCatalog()
                compose.onNodeWithTag(Tags.LIST).performScrollToKey("import")
                panelAction(Tags.IMPORT)
                deliver(pickers, ActivityResultContracts.OpenDocument::class.java, source)
                awaitText("Photo added to the catalog.")
                val catalog = fixture.catalog()
                val item = catalog.query().single()
                val asset = requireNotNull(catalog.sourceAsset(item.sourceAssetId))
                val identity = RegularPrecisionSource.Identity(sha256(original), original.size.toLong(), 3, 2)
                assertEquals(identity, asset.precisionIdentity())
                assertEquals(RegularPrecisionFormat.PNG16, asset.precisionFormat)
                select(item.id)
                panelAction(Tags.EXIF_ORIGINAL)
                awaitText("Original PNG EXIF")
                awaitText("Artist · $artist")
                tap("Close details")
                assertEquals(item, fixture.catalog().item(item.id))
                assertArrayEquals(original, fixture.read(source))

                try {
                    fixture.replace(source, pixels)
                    panelAction(Tags.EXIF_ORIGINAL)
                    awaitText("The catalog original changed or its PNG EXIF could not be read.")
                    compose.onNodeWithText("Artist · $artist").assertDoesNotExist()
                    tap("Close details")
                    assertArrayEquals(pixels, fixture.read(source))
                } finally {
                    fixture.replace(source, original)
                }
                assertEquals(asset, fixture.catalog().sourceAsset(asset.id))
                assertEquals(item, fixture.catalog().item(item.id))
                select(item.id)
                panelAction(Tags.OPEN_EDITS)
                val opened = awaitNative(fixture) { it.uri == source && it.precision == identity }
                assertEquals(RegularPrecisionFormat.PNG16, opened.precisionFormat)
                tap("Options")
                val command = compose.onNodeWithTag("workspace-command-export")
                if (!command.isDisplayed()) command.performScrollTo()
                val export = compose.onNode(hasTestTag("workspace-command-export") and isEnabled())
                compose.waitUntil(15_000) { export.isDisplayed() }
                panelAction("workspace-command-export")
                deliver(pickers, ActivityResultContracts.StartActivityForResult::class.java, output)
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithText("Saved 3 × 2 · 16-bit PNG", substring = true)
                        .fetchSemanticsNodes().isNotEmpty() && fixture.pendingExport() == null
                }
                val delivered = fixture.read(output)
                val expected = independentCatalogPng16Rows(pixels)
                val decoded = independentCatalogPng16Rows(delivered)
                for (row in expected.indices) for (sample in expected[row].indices) {
                    assertEquals(expected[row][sample].toDouble(), decoded[row][sample].toDouble(), 1.0)
                }
                assertNull(PrecisionPng16.readEmbeddedExif(delivered.inputStream()))
                assertArrayEquals(original, fixture.read(source))
                assertEquals(item, fixture.catalog().item(item.id))
            }
        }
    }

    @Test fun originalTiffXmpAppliesOnlySelectedMetadataAndKeepsTheNamedSource() =
        verifyOriginalTypedXmp(RegularPrecisionFormat.TIFF16)

    @Test fun originalPngXmpAppliesOnlySelectedMetadataAndKeepsTheNamedSource() =
        verifyOriginalTypedXmp(RegularPrecisionFormat.PNG16)

    @Test fun originalTiffIptcAppliesOnlySelectedFieldsAndKeepsTheNamedSource() =
        verifyOriginalTypedXmp(RegularPrecisionFormat.TIFF16, iptc = true)

    @Test fun originalDngXmpAppliesOnlySelectedMetadataAndKeepsTheNamedSource() =
        verifyOriginalTypedXmp(RegularPrecisionFormat.DNG)

    @Test fun originalDngIptcAppliesOnlySelectedFieldsAndKeepsTheNamedSource() =
        verifyOriginalTypedXmp(RegularPrecisionFormat.DNG, iptc = true)

    @Test fun originalDngLongIptcRetainsFieldsInReversedTiffWords() =
        verifyOriginalTypedXmp(RegularPrecisionFormat.DNG, iptc = true, longIptc = true)

    private fun verifyOriginalTypedXmp(
        format: RegularPrecisionFormat, iptc: Boolean = false, longIptc: Boolean = false
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tiff = format == RegularPrecisionFormat.TIFF16
        val dng = format == RegularPrecisionFormat.DNG
        val label = when {
            tiff -> "TIFF"
            dng -> "DNG"
            else -> "PNG"
        }
        val metadataKind = if (iptc) "IPTC" else "XMP"
        val project = "Named $label $metadataKind"
        val byLines = listOf("Zoe Frost", "Adrian Rivera")
        val copyright = "Bay Archive rights"
        val packet = if (iptc) {
            ByteArrayOutputStream().also { buffer ->
                DataOutputStream(buffer).use { output ->
                    val fields = byLines.map { 80 to it } + listOf(
                        5 to "Embedded $label title", 105 to "Embedded $label headline",
                        110 to "Embedded $label credit", 116 to copyright)
                    for ((dataset, text) in fields) {
                        val bytes = text.toByteArray(Charsets.US_ASCII)
                        output.writeByte(0x1c)
                        output.writeByte(2)
                        output.writeByte(dataset)
                        output.writeShort(bytes.size)
                        output.write(bytes)
                    }
                }
            }.toByteArray()
        } else """
            <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:p="http://ns.adobe.com/photoshop/1.0/">
                <rdf:Description rdf:about="" p:Credit="Embedded $label credit">
                    <dc:title><rdf:Alt><rdf:li xml:lang="x-default">Embedded $label title</rdf:li></rdf:Alt></dc:title>
                </rdf:Description>
            </rdf:RDF>
        """.trimIndent().encodeToByteArray()
        val tag = if (iptc) 33_723 else 700
        val original = when {
            longIptc -> {
                val padded = packet.copyOf((packet.size + 3) and -4)
                val reversed = ByteArray(padded.size) { index -> padded[index xor 3] }
                catalogTiffWithMetadata(reversed, tag, RegularDngTestBytes.linearRaw(), fieldType = 4)
            }
            dng -> catalogTiffWithMetadata(packet, tag, RegularDngTestBytes.linearRaw(), fieldType = if (iptc) 7 else 1)
            tiff -> catalogTiffWithMetadata(packet, tag)
            else -> catalogSrgbPng16(32_766, xmp = packet)
        }
        Fixture(context).use { fixture ->
            val uri = when {
                dng -> fixture.createPrecisionCatalogDocument("catalog-xmp.dng", original)
                tiff -> fixture.createCatalogDownload("catalog-xmp", original, extension = "tiff", mime = "image/tiff")
                else -> fixture.createCatalogDownload("catalog-xmp", original)
            }
            val siblingBytes = png(8, 61)
            val siblingUri = fixture.createPrivateCatalogDocument("xmp-sibling.png", siblingBytes)
            val siblingSource = RegularCatalog.SourceAsset(UUID.randomUUID(), siblingUri.toString(),
                sha256(siblingBytes), siblingBytes.size.toLong())
            val siblingId = UUID.randomUUID()
            fixture.changeCatalog {
                it.importOriginal(siblingSource, siblingId, UUID.randomUUID(), "Separate photo", EditDocument())
            }
            val sibling = requireNotNull(fixture.catalog().item(siblingId))
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                val pickers = PickerResults(expectBayerDng = dng)
                mount(host, fixture, pickers)
                openCatalog()
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(if (dng) Tags.IMPORT_DNG else "import")
                panelAction(if (dng) Tags.IMPORT_DNG else Tags.IMPORT)
                deliver(pickers, ActivityResultContracts.OpenDocument::class.java, uri)
                awaitText("Photo added to the catalog.")
                val catalog = fixture.catalog()
                val item = catalog.query().single { catalog.sourceAsset(it.sourceAssetId)?.uri == uri.toString() }
                val source = requireNotNull(catalog.sourceAsset(item.sourceAssetId))
                val identity = if (dng) {
                    RegularDngTestBytes.linearRawIdentity.copy(sha256 = sha256(original), byteLength = original.size.toLong())
                } else {
                    RegularPrecisionSource.Identity(sha256(original), original.size.toLong(), 3, 2)
                }
                assertEquals(identity, source.precisionIdentity())
                assertEquals(format, source.precisionFormat)
                if (tiff) assertEquals(RegularCatalog.Tiff16(3, 2, RegularWorkingProfile.SRGB), source.tiff16)
                assertNull(item.metadata.creditLine)

                select(item.id)
                if (!tiff && !dng) compose.onNodeWithTag(Tags.IPTC_ORIGINAL).assertDoesNotExist()
                fun review() {
                    panelAction(if (iptc) Tags.IPTC_ORIGINAL else Tags.XMP_ORIGINAL)
                    awaitText("$metadataKind from original $label")
                    awaitText("Title · Embedded $label title")
                    if (iptc) awaitText("Headline · Embedded $label headline")
                    awaitText("Credit · Embedded $label credit")
                    if (iptc) {
                        awaitText("Creators\n" + byLines.joinToString("\n"))
                        awaitText("Copyright notice · $copyright")
                    }
                    assertEquals(item, fixture.catalog().item(item.id))
                }
                review()
                panelAction(CatalogXmpTags.CANCEL)
                assertEquals(item, fixture.catalog().item(item.id))

                review()
                val changed = original.copyOf().apply { this[lastIndex] = ' '.code.toByte() }
                try {
                    fixture.replace(uri, changed)
                    panelAction(CatalogXmpTags.APPLY)
                    awaitText("The catalog original changed or became unavailable.")
                    assertEquals(item, fixture.catalog().item(item.id))
                    assertArrayEquals(changed, fixture.read(uri))
                } finally {
                    fixture.replace(uri, original)
                }
                panelAction(CatalogXmpTags.CANCEL)

                review()
                val excludedField = if (iptc) "headline" else "title"
                compose.onNodeWithTag("regular-catalog-xmp-field-$excludedField")
                    .assertIsOn().performClick().assertIsOff()
                panelAction(CatalogXmpTags.APPLY)
                awaitText(if (iptc) "IPTC metadata imported." else "Original XMP metadata imported.")
                val updated = item.copy(version = item.version + 1,
                    metadata = item.metadata.copy(name = if (iptc) "Embedded $label title" else item.metadata.name,
                        creditLine = "Embedded $label credit",
                        copyrightNotice = copyright.takeIf { iptc }, creators = byLines.takeIf { iptc }))
                assertEquals(updated, fixture.catalog().item(item.id))
                assertEquals(sibling, fixture.catalog().item(siblingId))
                assertArrayEquals(original, fixture.read(uri))

                select(item.id)
                panelAction(Tags.OPEN_EDITS)
                val opened = awaitNative(fixture) { it.uri == uri && it.precision == identity }
                assertEquals(format, opened.precisionFormat)
                assertEquals("regular-catalog:${source.id}", opened.sourceId)
                tap("Options")
                panelAction("workspace-command-save")
                awaitText("Save editable project")
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(project)
                tap("Save")
                awaitText("Project saved on your phone")
                val named = awaitNative(fixture) { it.ownerId == opened.ownerId && it.savedRef?.name == project }

                host.recreate()
                mount(host, fixture, PickerResults())
                tap("Options")
                panelAction("workspace-command-open_project")
                awaitText(project)
                compose.onNodeWithText(project, substring = false).performScrollTo().assertIsDisplayed().performClick()
                tap("Open project")
                val reopened = awaitNative(fixture) {
                    it.ownerId != named.ownerId && it.savedRef == named.savedRef && it.precision == identity
                }
                assertEquals(opened.document, reopened.document)
                assertEquals(opened.sourceId, reopened.sourceId)
                assertEquals(format, reopened.precisionFormat)
                assertEquals(uri, reopened.uri)
                val reopenedCatalog = fixture.catalog()
                assertEquals(updated, reopenedCatalog.item(item.id))
                assertEquals(sibling, reopenedCatalog.item(siblingId))
                assertEquals(source, reopenedCatalog.sourceAsset(source.id))
                assertArrayEquals(original, fixture.read(uri))
                assertArrayEquals(siblingBytes, fixture.read(siblingUri))
            }
        }
    }

    private fun catalogTiffWithMetadata(
        packet: ByteArray, tag: Int, original: ByteArray = catalogSrgbTiff16(.5f), fieldType: Int = 1
    ): ByteArray {
        val header = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
        val oldIfd = header.getInt(4)
        val count = header.getShort(oldIfd).toInt()
        val firstEntry = oldIfd + 2
        val insertion = (0 until count).first { header.getShort(firstEntry + it * 12).toInt() and 65_535 > tag }
        val newIfd = (original.size + 1) and -2
        val packetOffset = newIfd + 2 + (count + 1) * 12 + 4
        return original.copyOf(packetOffset + packet.size).also { bytes ->
            val tiff = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            tiff.putInt(4, newIfd)
            tiff.position(newIfd)
            tiff.putShort((count + 1).toShort())
            tiff.put(original, firstEntry, insertion * 12)
            val fieldCount = if (fieldType == 4) packet.size / 4 else packet.size
            tiff.putShort(tag.toShort()).putShort(fieldType.toShort()).putInt(fieldCount).putInt(packetOffset)
            tiff.put(original, firstEntry + insertion * 12, (count - insertion) * 12).putInt(0)
            tiff.put(packet)
        }
    }

    @Test fun catalogCopyrightNoticeEditsAndRoundTripsDefaultXmpWithoutChangingThePhoto() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val title = "Rights target"
            val field = "regular-catalog-copyright"
            val authored = "© Café & Co.\nEditorial rights"
            val imported = "© Studio & <press> 山"
            val dc = "http://purl.org/dc/elements/1.1/"
            val rdf = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
            val xmlNamespace = "http://www.w3.org/XML/1998/namespace"
            fun packet(alternatives: String, attributes: String = "") = """
                <r:RDF xmlns:r="$rdf" xmlns:d="$dc" xmlns:x="http://ns.adobe.com/xap/1.0/">
                    <r:Description r:about="" $attributes><d:rights><r:Alt>$alternatives</r:Alt></d:rights></r:Description>
                </r:RDF>
            """.trimIndent().toByteArray()
            val sourceBytes = png(8, 52)
            val source = fixture.createCatalogDownload("rights-source", sourceBytes)
            val localized = "<r:li xml:lang=\"fr\">Notice locale</r:li>"
            val keepBytes = packet(localized, "x:Rating=\"3\"")
            val replaceBytes = packet("<r:li xml:lang=\"x-default\">© Studio &amp; &lt;press&gt; 山</r:li>$localized")
            val clearBytes = packet("<r:li xml:lang=\"x-default\"/>")
            val keep = fixture.createPrivateCatalogDocument("rights-keep.xmp", keepBytes)
            val replace = fixture.createPrivateCatalogDocument("rights-replace.xmp", replaceBytes)
            val clear = fixture.createPrivateCatalogDocument("rights-clear.xmp", clearBytes)
            val published = fixture.createPrivateCatalogDocument("rights-export.xmp", byteArrayOf())
            val clearedExport = fixture.createPrivateCatalogDocument("rights-export-clear.xmp", byteArrayOf())
            val asset = RegularCatalog.SourceAsset(UUID.randomUUID(), source.toString(),
                sha256(sourceBytes), sourceBytes.size.toLong())
            val itemId = UUID.randomUUID()
            val recipe = EditDocument(grade = Grade(exposure = -.25f))
            fixture.changeCatalog { it.importOriginal(asset, itemId, UUID.randomUUID(), title, recipe) }
            val first = requireNotNull(fixture.catalog().item(itemId))
            fixture.changeCatalog {
                it.updateItem(itemId, first.version, first.metadata.copy(description = "Existing description",
                    creditLine = "Existing credit", tags = setOf("editorial")))
            }
            val seed = requireNotNull(fixture.catalog().item(itemId))
            assertNull(seed.metadata.copyrightNotice)
            val mountedOptions = compose.onNode(hasTestTag("workspace-options") and isEnabled())
            val authoredItem = seed.copy(version = seed.version + 1, metadata = seed.metadata.copy(copyrightNotice = authored))
            val working = ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                select(itemId)
                panelAction(Tags.OPEN_EDITS)
                val owner = awaitNative(fixture) {
                    it.uri == source && it.document == recipe && it.sourceId == "regular-catalog:" + asset.id
                }
                compose.waitUntil(15_000) { mountedOptions.isDisplayed() }
                openCatalog()
                select(itemId)
                panelAction("regular-catalog-edit-details")
                compose.onNodeWithTag(field).performScrollTo().performTextReplacement(authored)
                panelAction("regular-catalog-save-details")
                awaitText("Photo details saved.")
                assertEquals(authoredItem, fixture.catalog().item(itemId))
                assertEquals(owner, fixture.native())
                owner
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                val pickers = PickerResults(expectedXmpName = "$title.xmp")
                mount(host, fixture, pickers)
                compose.waitUntil(15_000) { mountedOptions.isDisplayed() }
                assertEquals(working, awaitNative(fixture) { it.ownerId == working.ownerId && it.uri == source })
                openCatalog()
                select(itemId)
                panelAction("regular-catalog-edit-details")
                val reopened = compose.onNodeWithTag(field).performScrollTo()
                assertEquals(authored, reopened.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                reopened.performTextReplacement("Unsaved notice")
                compose.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog())).performClick()
                assertEquals(authoredItem, fixture.catalog().item(itemId))

                fun openXmp() {
                    select(itemId)
                    panelAction(Tags.XMP_SIDECAR)
                }
                fun importXmp(input: Uri) {
                    panelAction(CatalogXmpTags.IMPORT)
                    deliver(pickers, ActivityResultContracts.OpenDocument::class.java, input)
                }
                fun applyXmp() {
                    panelAction(CatalogXmpTags.APPLY)
                    awaitText("XMP metadata imported.")
                }
                fun exportNotice(destination: Uri, expected: String) {
                    panelAction(CatalogXmpTags.EXPORT)
                    deliver(pickers, ActivityResultContracts.CreateDocument::class.java, destination)
                    awaitText("XMP sidecar verified.")
                    val bytes = fixture.read(destination)
                    val xml = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
                        .newDocumentBuilder().parse(bytes.inputStream())
                    val notices = xml.getElementsByTagNameNS(dc, "rights")
                    assertEquals(1, notices.length)
                    val notice = notices.item(0) as org.w3c.dom.Element
                    val alternatives = notice.getElementsByTagNameNS(rdf, "Alt")
                    assertEquals(1, alternatives.length)
                    val values = (alternatives.item(0) as org.w3c.dom.Element).getElementsByTagNameNS(rdf, "li")
                    assertEquals(1, values.length)
                    val value = values.item(0) as org.w3c.dom.Element
                    assertEquals("x-default", value.getAttributeNS(xmlNamespace, "lang"))
                    assertEquals(expected, value.textContent)
                }

                openXmp()
                importXmp(keep)
                awaitText("Rating · 3 stars")
                compose.onNodeWithText("Clear copyright notice").assertDoesNotExist()
                compose.onNodeWithText("Copyright notice · Notice locale").assertDoesNotExist()
                assertEquals(authoredItem, fixture.catalog().item(itemId))
                applyXmp()
                val keptItem = authoredItem.copy(version = authoredItem.version + 1,
                    metadata = authoredItem.metadata.copy(rating = 3))
                assertEquals(keptItem, fixture.catalog().item(itemId))

                openXmp()
                importXmp(replace)
                awaitText("Copyright notice · $imported")
                assertEquals(keptItem, fixture.catalog().item(itemId))
                applyXmp()
                val replacedItem = keptItem.copy(version = keptItem.version + 1,
                    metadata = keptItem.metadata.copy(copyrightNotice = imported))
                assertEquals(replacedItem, fixture.catalog().item(itemId))

                openXmp()
                exportNotice(published, imported)
                importXmp(clear)
                awaitText("Clear copyright notice")
                panelAction(CatalogXmpTags.CANCEL)
                assertEquals(replacedItem, fixture.catalog().item(itemId))
                importXmp(clear)
                awaitText("Clear copyright notice")
                applyXmp()
                val clearedItem = replacedItem.copy(version = replacedItem.version + 1,
                    metadata = replacedItem.metadata.copy(copyrightNotice = ""))
                assertEquals(clearedItem, fixture.catalog().item(itemId))
                openXmp()
                exportNotice(clearedExport, "")
                assertEquals(clearedItem, fixture.catalog().item(itemId))
                assertEquals(working, fixture.native())
                assertEquals(asset, fixture.catalog().sourceAsset(asset.id))
                assertArrayEquals(sourceBytes, fixture.read(source))
                assertArrayEquals(keepBytes, fixture.read(keep))
                assertArrayEquals(replaceBytes, fixture.read(replace))
                assertArrayEquals(clearBytes, fixture.read(clear))
            }
        }
    }

    @Test fun catalogCreatorKeepsVirtualCopyOwnershipAndOrderedXmpAcrossReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val title = "Creator virtual copy"
            val field = "regular-catalog-creators"
            val authored = listOf("東京 🦊", "Zoë, Studio")
            val imported = listOf("山, Press", "Café & <Editorial>")
            val rdf = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
            val dc = "http://purl.org/dc/elements/1.1/"
            fun packet(body: String) = """
                <r:RDF xmlns:r="$rdf" xmlns:d="$dc" xmlns:x="http://ns.adobe.com/xap/1.0/">
                    <r:Description r:about="">$body</r:Description>
                </r:RDF>
            """.trimIndent().toByteArray()
            val keepBytes = packet("<x:Rating>3</x:Rating>")
            val replaceBytes = packet("<d:creator><r:Seq><r:li>山, Press</r:li>" +
                "<r:li>Café &amp; &lt;Editorial&gt;</r:li></r:Seq></d:creator>")
            val clearProperty = "<d:creator><r:Seq/></d:creator>"
            val clearBytes = packet(clearProperty)
            val duplicateBytes = packet("<x:Rating>5</x:Rating>$clearProperty$clearProperty")
            val keep = fixture.createPrivateCatalogDocument("creators-keep.xmp", keepBytes)
            val replace = fixture.createPrivateCatalogDocument("creators-replace.xmp", replaceBytes)
            val clear = fixture.createPrivateCatalogDocument("creators-clear.xmp", clearBytes)
            val duplicate = fixture.createPrivateCatalogDocument("creators-invalid.xmp", duplicateBytes)
            val exported = fixture.createPrivateCatalogDocument("creators-export.xmp", byteArrayOf())
            val clearedExport = fixture.createPrivateCatalogDocument("creators-export-clear.xmp", byteArrayOf())

            val sourceBytes = png(8, 46)
            val source = fixture.createCatalogDownload("creators-original", sourceBytes)
            val asset = RegularCatalog.SourceAsset(UUID.randomUUID(), source.toString(), sha256(sourceBytes),
                sourceBytes.size.toLong())
            val originalId = UUID.randomUUID()
            val copyId = UUID.randomUUID()
            val recipe = EditDocument(grade = Grade(exposure = -.3f))
            fixture.changeCatalog { catalog ->
                val original = (catalog.importOriginal(asset, originalId, UUID.randomUUID(), "Creator original",
                    EditDocument()) as RegularCatalog.Update.Accepted).catalog
                original.virtualCopy(originalId, 1, copyId, UUID.randomUUID(), title, recipe)
            }
            val original = requireNotNull(fixture.catalog().item(originalId))
            val initial = requireNotNull(fixture.catalog().item(copyId))
            assertNull(initial.metadata.creators)
            assertEquals(RegularCatalog.ItemOrigin.VirtualCopy(originalId), initial.origin)
            val authoredItem = initial.copy(version = initial.version + 1, metadata = initial.metadata.copy(creators = authored))
            val mountedOptions = compose.onNode(hasTestTag("workspace-options") and isEnabled())
            val working = ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                select(copyId)
                panelAction(Tags.OPEN_EDITS)
                val owner = awaitNative(fixture) {
                    it.uri == source && it.document == recipe && it.sourceId == "regular-catalog:" + asset.id
                }
                compose.waitUntil(15_000) { mountedOptions.isDisplayed() }
                openCatalog()
                select(copyId)
                panelAction("regular-catalog-edit-details")
                compose.onNodeWithTag(field).performScrollTo().performTextReplacement(authored.joinToString("\n"))
                panelAction("regular-catalog-save-details")
                awaitText("Photo details saved.")
                assertEquals(authoredItem, fixture.catalog().item(copyId))
                assertEquals(original, fixture.catalog().item(originalId))
                assertEquals(owner, fixture.native())
                owner
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                val pickers = PickerResults(expectedXmpName = "$title.xmp")
                mount(host, fixture, pickers)
                compose.waitUntil(15_000) { mountedOptions.isDisplayed() }
                assertEquals(working, awaitNative(fixture) { it.ownerId == working.ownerId && it.uri == source })
                openCatalog()
                select(copyId)
                panelAction("regular-catalog-edit-details")
                fun retainClick(tag: String): () -> Boolean {
                    val node = compose.onNodeWithTag(tag)
                    if (!node.isDisplayed()) node.performScrollTo()
                    return requireNotNull(node.assertIsDisplayed().assertIsEnabled()
                        .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                }
                fun cancelDetails() {
                    compose.onNode(hasText("Cancel", substring = false) and hasAnyAncestor(isDialog())).performClick()
                }

                val names = compose.onNodeWithTag(field).performScrollTo()
                assertEquals(authored.joinToString("\n"), names.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                names.performTextReplacement("Canceled creator")
                val retainedSave = retainClick("regular-catalog-save-details")
                cancelDetails()
                panelAction("regular-catalog-edit-details")
                val freshNames = compose.onNodeWithTag(field).performScrollTo()
                compose.runOnIdle { assertTrue(retainedSave()) }
                assertEquals(authored.joinToString("\n"),
                    freshNames.assertIsDisplayed().fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                assertEquals(authoredItem, fixture.catalog().item(copyId))
                assertEquals(original, fixture.catalog().item(originalId))
                cancelDetails()
                compose.onNodeWithTag(Tags.item(copyId)).assertIsSelected()

                fun openXmp() {
                    select(copyId)
                    panelAction(Tags.XMP_SIDECAR)
                }
                fun importXmp(input: Uri) {
                    panelAction(CatalogXmpTags.IMPORT)
                    deliver(pickers, ActivityResultContracts.OpenDocument::class.java, input)
                }
                fun applyXmp() {
                    panelAction(CatalogXmpTags.APPLY)
                    awaitText("XMP metadata imported.")
                }
                fun exportCreators(destination: Uri, expected: List<String>, whilePickerPending: () -> Unit = {}) {
                    panelAction(CatalogXmpTags.EXPORT)
                    compose.waitUntil(15_000) {
                        pickers.pendingContract == ActivityResultContracts.CreateDocument::class.java
                    }
                    whilePickerPending()
                    compose.runOnIdle { pickers.deliver(destination) }
                    awaitText("XMP sidecar verified.")
                    val xml = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
                        .newDocumentBuilder().parse(fixture.read(destination).inputStream())
                    val properties = xml.getElementsByTagNameNS(dc, "creator")
                    assertEquals(1, properties.length)
                    val sequences = (properties.item(0) as org.w3c.dom.Element).getElementsByTagNameNS(rdf, "Seq")
                    assertEquals(1, sequences.length)
                    val names = (sequences.item(0) as org.w3c.dom.Element).getElementsByTagNameNS(rdf, "li")
                    assertEquals(expected, List(names.length) { names.item(it).textContent })
                }

                openXmp()
                importXmp(keep)
                awaitText("Rating · 3 stars")
                assertEquals(authoredItem, fixture.catalog().item(copyId))
                applyXmp()
                val kept = authoredItem.copy(version = authoredItem.version + 1, metadata = authoredItem.metadata.copy(rating = 3))
                assertEquals(kept, fixture.catalog().item(copyId))

                openXmp()
                importXmp(replace)
                awaitText("Creators\n" + imported.joinToString("\n"))
                assertEquals(kept, fixture.catalog().item(copyId))
                applyXmp()
                val replaced = kept.copy(version = kept.version + 1, metadata = kept.metadata.copy(creators = imported))
                assertEquals(replaced, fixture.catalog().item(copyId))

                openXmp()
                exportCreators(exported, imported)
                importXmp(clear)
                awaitText("Clear creators")
                val retainedApply = requireNotNull(compose.onNodeWithTag(CatalogXmpTags.APPLY)
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                panelAction(CatalogXmpTags.CANCEL)
                assertEquals(replaced, fixture.catalog().item(copyId))
                importXmp(duplicate)
                awaitText("An XMP field occurs more than once.")
                compose.onNodeWithTag(CatalogXmpTags.APPLY).assertDoesNotExist()
                compose.runOnIdle { assertTrue(retainedApply()) }
                assertEquals(replaced, fixture.catalog().item(copyId))
                importXmp(clear)
                awaitText("Clear creators")
                applyXmp()
                val cleared = replaced.copy(version = replaced.version + 1, metadata = replaced.metadata.copy(creators = emptyList()))
                assertEquals(cleared, fixture.catalog().item(copyId))
                select(originalId)
                val selectOriginal = retainClick(Tags.item(originalId))
                val openOriginalSidecar = retainClick(Tags.XMP_SIDECAR)
                openXmp()
                val importFromIdleCopy = retainClick(CatalogXmpTags.IMPORT)
                val exportFromIdleCopy = retainClick(CatalogXmpTags.EXPORT)
                exportCreators(clearedExport, emptyList()) {
                    compose.runOnIdle {
                        assertTrue(importFromIdleCopy())
                        assertTrue(exportFromIdleCopy())
                        assertTrue(selectOriginal())
                        assertTrue(openOriginalSidecar())
                    }
                    compose.onNode(hasText(title, substring = false) and hasAnyAncestor(isDialog()))
                        .performScrollTo().assertIsDisplayed()
                    compose.onNode(hasText(original.metadata.name, substring = false) and hasAnyAncestor(isDialog()))
                        .assertDoesNotExist()
                    assertEquals(cleared, fixture.catalog().item(copyId))
                    assertEquals(original, fixture.catalog().item(originalId))
                    assertEquals(working, fixture.native())
                    assertArrayEquals(byteArrayOf(), fixture.read(clearedExport))
                }
                panelAction(CatalogXmpTags.CANCEL)
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(originalId))
                compose.onNodeWithTag(Tags.item(originalId)).assertIsSelected()

                fun rejectApplyFromCopy(openNewDialog: Boolean) {
                    openXmp()
                    val importFromCopy = retainClick(CatalogXmpTags.IMPORT)
                    val exportFromCopy = retainClick(CatalogXmpTags.EXPORT)
                    importXmp(replace)
                    awaitText("Creators\n" + imported.joinToString("\n"))
                    val applyFromCopy = retainClick(CatalogXmpTags.APPLY)
                    compose.runOnIdle {
                        assertTrue(importFromCopy())
                        assertTrue(exportFromCopy())
                        assertNull(pickers.pendingContract)
                        assertTrue(selectOriginal())
                        if (openNewDialog) {
                            assertTrue(openOriginalSidecar())
                            assertTrue(importFromCopy())
                            assertTrue(exportFromCopy())
                            assertNull(pickers.pendingContract)
                        }
                        assertTrue(applyFromCopy())
                    }
                    compose.waitForIdle()
                    assertEquals(cleared, fixture.catalog().item(copyId))
                    assertEquals(original, fixture.catalog().item(originalId))
                }
                rejectApplyFromCopy(openNewDialog = false)
                panelAction(CatalogXmpTags.CANCEL)
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(originalId))
                compose.onNodeWithTag(Tags.item(originalId)).assertIsSelected()
                rejectApplyFromCopy(openNewDialog = true)
                compose.onNode(hasText(original.metadata.name, substring = false) and hasAnyAncestor(isDialog()))
                    .assertIsDisplayed()
                importXmp(replace)
                awaitText("Creators\n" + imported.joinToString("\n"))
                applyXmp()
                val updatedOriginal = original.copy(version = original.version + 1,
                    metadata = original.metadata.copy(creators = imported))
                assertEquals(updatedOriginal, fixture.catalog().item(originalId))
                assertEquals(cleared, fixture.catalog().item(copyId))
                assertEquals(asset, fixture.catalog().sourceAsset(asset.id))
                assertEquals(working, fixture.native())
                assertArrayEquals(sourceBytes, fixture.read(source))
                for ((uri, bytes) in listOf(keep to keepBytes, replace to replaceBytes, clear to clearBytes, duplicate to duplicateBytes)) {
                    assertArrayEquals(bytes, fixture.read(uri))
                }
            }
        }
    }

    @Test fun photoStacksReopenInOrderAndKeepCatalogAndActivePhotoOwnershipIndependent() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val originals = listOf(png(8, 29), png(8, 57), png(8, 83))
            val photos = originals.map(fixture::createMedia)
            val ids = List(3) { UUID.randomUUID() }
            val names = listOf("Separate photo", "Bridge detail", "Bridge panorama")
            val activeEdit = EditDocument(grade = Grade(exposure = .35f))
            fixture.changeCatalog { empty ->
                var current = empty
                for (index in 0..2) {
                    val data = originals[index]
                    val identity = RegularCatalog.SourceAsset(UUID.randomUUID(), photos[index].toString(),
                        sha256(data), data.size.toLong())
                    val recipe = if (index == 1) activeEdit else EditDocument()
                    val imported = current.importOriginal(identity, ids[index], UUID.randomUUID(), names[index], recipe)
                    current = (imported as RegularCatalog.Update.Accepted).catalog
                }
                RegularCatalog.Update.Accepted(current)
            }
            val retained = fixture.catalog().dehydrate()
            lateinit var dirty: NativeRegularState
            lateinit var created: RegularCatalog.Stack

            fun openStacks() {
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(StackTags.OPEN)
                panelAction(StackTags.OPEN)
            }
            fun chooseCandidate(id: UUID) {
                compose.onNodeWithTag(StackTags.CANDIDATES).performScrollToKey(id)
                compose.onNodeWithTag(StackTags.candidate(id)).assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click() }
            }
            fun clickSave() {
                compose.onNodeWithTag(StackTags.SAVE).assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click() }
            }
            fun retainStackAction(tag: String) = requireNotNull(
                compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled()
                    .fetchSemanticsNode().config[SemanticsActions.OnClick].action
            )
            fun cancelStackForm() {
                compose.onNodeWithText("Cancel", substring = false).assertIsDisplayed().assertIsEnabled()
                    .performTouchInput { click() }
            }

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                select(ids[0])
                panelAction(Tags.OPEN_ORIGINAL)
                val opened = awaitNative(fixture) { it.uri == photos[0] }
                tap("Golden")
                dirty = awaitNative(fixture) { it.ownerId == opened.ownerId && it.document != opened.document }

                openCatalog()
                openStacks()
                panelAction(StackTags.NEW)
                compose.onNodeWithTag(StackTags.NAME).assertIsDisplayed().performTextReplacement("Bridge series")
                assertEquals(0, fixture.catalog().stacks().size)
                chooseCandidate(ids[1])
                compose.onNodeWithTag(StackTags.SAVE).assertIsNotEnabled()
                chooseCandidate(ids[2])
                compose.onNodeWithTag(StackTags.CANDIDATES).performScrollToKey(ids[2])
                panelAction(StackTags.top(ids[2]))
                clickSave()
                awaitText("Photo stack saved.")
                created = fixture.catalog().stacks().single()
                assertEquals("Bridge series", created.name)
                assertEquals(listOf(ids[2], ids[1]), created.memberIds)
                assertEquals(1L, created.version)
                assertEquals(retained.items, fixture.catalog().dehydrate().items)
                assertEquals(retained.sources, fixture.catalog().dehydrate().sources)
                assertEquals(dirty, fixture.native())
            }

            ActivityScenario.launch(MainActivity::class.java).use { fresh ->
                mount(fresh, fixture, PickerResults())
                awaitText("Golden")
                assertEquals(dirty, fixture.native())
                openCatalog()
                openStacks()
                val stack = StackTags.stack(created.id)
                compose.onNodeWithTag(stack).assertIsDisplayed()
                    .assertTextContains("2 photos · Top photo: Bridge panorama · Original item")
                panelAction(stack)
                val high = compose.onNodeWithTag(StackTags.member(ids[2])).assertIsDisplayed()
                val low = compose.onNodeWithTag(StackTags.member(ids[1])).assertIsDisplayed()
                assertTrue(high.fetchSemanticsNode().boundsInRoot.top < low.fetchSemanticsNode().boundsInRoot.top)
                assertEquals(dirty, fixture.native())

                panelAction(StackTags.EDIT)
                compose.onNodeWithTag(StackTags.NAME).performTextReplacement("Canceled stack name")
                val canceledSave = retainStackAction(StackTags.SAVE)
                cancelStackForm()
                panelAction(StackTags.EDIT)
                val newDraft = compose.onNodeWithTag(StackTags.NAME)
                newDraft.performTextReplacement("Stale name")
                compose.runOnIdle { canceledSave() }
                newDraft.assertIsDisplayed().assertTextContains("Stale name")
                assertEquals(created, fixture.catalog().stack(created.id))
                assertEquals(dirty, fixture.native())

                fixture.changeCatalog { it.saveStack(created.id, created.version, "Verified bridge series", created.memberIds) }
                clickSave()
                awaitText("The catalog changed. Check the refreshed entries before trying again.")
                val independent = requireNotNull(fixture.catalog().stack(created.id))
                assertEquals(created.copy(version = 2, name = "Verified bridge series"), independent)
                assertEquals(dirty, fixture.native())

                panelAction(StackTags.EDIT)
                compose.onNodeWithTag(StackTags.CANDIDATES).performScrollToKey(ids[1])
                panelAction(StackTags.top(ids[1]))
                clickSave()
                awaitText("Photo stack saved.")
                val reordered = requireNotNull(fixture.catalog().stack(created.id))
                assertEquals(independent.copy(version = 3, memberIds = listOf(ids[1], ids[2])), reordered)
                assertEquals(dirty, fixture.native())

                panelAction(StackTags.member(ids[1]))
                awaitText("Save this photo project, discard the unsaved changes, or cancel.")
                tap("Cancel")
                compose.onNodeWithTag(Tags.PANEL).assertIsDisplayed()
                assertEquals(dirty, fixture.native())
                assertEquals(reordered, fixture.catalog().stack(created.id))

                openStacks()
                panelAction(stack)
                panelAction(StackTags.member(ids[1]))
                awaitText("Save this photo project, discard the unsaved changes, or cancel.")
                tap("Discard")
                val opened = awaitNative(fixture) { it.uri == photos[1] && it.ownerId != dirty.ownerId }
                assertEquals(activeEdit, opened.document)
                assertEquals(activeEdit, opened.clean)

                openCatalog()
                openStacks()
                panelAction(stack)
                panelAction(StackTags.REMOVE)
                val canceledUnstack = retainStackAction(StackTags.CONFIRM_REMOVE)
                cancelStackForm()
                panelAction(StackTags.REMOVE)
                compose.runOnIdle { canceledUnstack() }
                compose.onNodeWithTag(StackTags.CONFIRM_REMOVE).assertIsDisplayed().assertIsEnabled()
                assertEquals(reordered, fixture.catalog().stack(created.id))
                assertEquals(opened, fixture.native())
                panelAction(StackTags.CONFIRM_REMOVE)
                awaitText("Photos unstacked.")
                val final = fixture.catalog().dehydrate()
                assertEquals(retained.copy(allocatedIds = retained.allocatedIds + created.id), final)
                assertEquals(opened, fixture.native())
                photos.forEachIndexed { index, uri -> assertArrayEquals(originals[index], fixture.read(uri)) }
            }
        }
    }

    @Test fun photoStackDistinguishesTheOriginalFromAnEditedVirtualCopyWithTheSameName() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Fixture(context).use { fixture ->
            val bytes = png(8, 171)
            val source = fixture.createMedia(bytes)
            val sourceId = UUID.randomUUID()
            val originalId = UUID.randomUUID()
            val originalRevision = UUID.randomUUID()
            val copyId = UUID.randomUUID()
            val copyRevision = UUID.randomUUID()
            val label = "Pier at dawn"
            val edits = EditDocument(grade = Grade(exposure = .35f))
            fixture.changeCatalog { catalog ->
                val asset = RegularCatalog.SourceAsset(sourceId, source.toString(), sha256(bytes), bytes.size.toLong())
                val imported = catalog.importOriginal(asset, originalId, originalRevision, label, EditDocument())
                    as RegularCatalog.Update.Accepted
                imported.catalog.virtualCopy(originalId, 1, copyId, copyRevision, label, edits)
            }
            val retained = fixture.catalog().dehydrate()
            fun openStacks() {
                compose.onNodeWithTag(Tags.LIST).performScrollToKey(StackTags.OPEN)
                panelAction(StackTags.OPEN)
            }

            lateinit var saved: RegularCatalog.Stack
            ActivityScenario.launch(MainActivity::class.java).use { host ->
                mount(host, fixture, PickerResults())
                openCatalog()
                openStacks()
                panelAction(StackTags.NEW)
                compose.onNodeWithTag(StackTags.NAME).performTextReplacement("Pier versions")
                fun choose(detail: String) {
                    val row = hasText(label, substring = false) and hasText(detail, substring = false)
                    compose.onNodeWithTag(StackTags.CANDIDATES).performScrollToNode(row)
                    compose.onNode(row).assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
                }
                choose("Original item · Add to stack")
                choose("Virtual copy of $label · Add to stack")
                panelAction(StackTags.top(copyId))
                panelAction(StackTags.SAVE)
                awaitText("Photo stack saved.")
                saved = fixture.catalog().stacks().single()
                assertEquals(listOf(copyId, originalId), saved.memberIds)
            }

            ActivityScenario.launch(MainActivity::class.java).use { fresh ->
                mount(fresh, fixture, PickerResults())
                openCatalog()
                openStacks()
                compose.onNodeWithTag(StackTags.stack(saved.id)).assertIsDisplayed()
                    .assertTextContains("2 photos · Top photo: $label · Virtual copy of $label")
                panelAction(StackTags.stack(saved.id))
                compose.onNode(hasText(label, substring = false) and
                    hasText("Original item · Open photo", substring = false)).assertIsDisplayed()
                val editedCopy = hasText(label, substring = false) and
                    hasText("Virtual copy of $label · Top photo · Open photo", substring = false)
                compose.onNode(editedCopy).assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
                val opened = awaitNative(fixture) { it.uri == source && it.document == edits }
                assertEquals(edits, opened.clean)
                val catalog = fixture.catalog()
                assertEquals(originalRevision, catalog.item(originalId)?.head?.id)
                assertEquals(copyRevision, catalog.item(copyId)?.head?.id)
                assertEquals(retained.items, catalog.dehydrate().items)
                assertEquals(retained.sources, catalog.dehydrate().sources)
                assertEquals(saved, catalog.stack(saved.id))
                assertArrayEquals(bytes, fixture.read(source))
            }
        }
    }

    private fun awaitCurrentCopyOutcome(fixture: Fixture): String {
        var latest: String? = null
        fun visible(tag: String): Boolean = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        try {
            compose.waitUntil(15_000) {
                latest = compose.onAllNodesWithTag(Tags.STATUS).fetchSemanticsNodes().singleOrNull()
                    ?.config?.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
                latest != null && latest != "Working…"
            }
        } catch (failure: ComposeTimeoutException) {
            val draft = visible(Tags.NAME)
            val button = visible(Tags.SUBMIT_NAME)
            val root = fixture.native()
            val revisions = fixture.catalog().query().map { it.id to it.head.id }
            throw AssertionError("Current-edit copy did not settle. " +
                "status=$latest, nameField=$draft, submit=$button, " +
                "nativeOwner=${root?.ownerId}, nativeSource=${root?.sourceId}, catalogRevisions=$revisions", failure)
        }
        val result = checkNotNull(latest)
        routePhase("current-copy:settled", result)
        return result
    }

    private fun awaitRetry(fixture: Fixture, attempt: String) {
        compose.waitUntil(15_000) {
            fixture.pendingExport()?.let { it.id == attempt && it.phase == PendingExportPhase.RETRY } == true
        }
    }

    private fun assertFrozenCatalogRecipe(record: PendingExport, source: Uri, bytes: ByteArray) {
        val request = requireNotNull(PhotoExportRequest.decode(record))
        assertEquals(source, request.source)
        assertEquals(EditDocument(), request.edits)
        assertEquals(CatalogMediaIdentity(sha256(bytes), bytes.size.toLong()), request.catalogIdentity)
        assertNull(request.precision)
        val wrapped = requireNotNull(PendingImageRecipe.decode(record.recipe))
        val missingIdentity = JSONObject(wrapped.payload).apply { remove("catalogSource") }
        assertNull(PhotoExportRequest.decode(record.copy(recipe = wrapped.copy(payload = missingIdentity.toString()).encode())))
        val legacyPayload = JSONObject().apply {
            put("source", source.toString())
            put("edits", EditDocumentCodec.encodeBounded(EditDocument()))
        }.toString()
        val legacyWire = PendingImageRecipe(request.settings, legacyPayload).encode()
        assertEquals(legacyWire, PhotoExportRequest(source, request.settings, EditDocument()).encode())
        assertNull(requireNotNull(PhotoExportRequest.decode(record.copy(recipe = legacyWire))).catalogIdentity)
    }

    private fun routeTracing(): Boolean =
        InstrumentationRegistry.getArguments().getString("catalogRouteTrace") == "true"

    private fun routePhase(phase: String, detail: String? = null) {
        if (!routeTracing()) return
        val status = Bundle().apply {
            putString("gz_catalog_phase", phase)
            putLong("gz_catalog_elapsed_ms", SystemClock.elapsedRealtime())
            detail?.let { putString("gz_catalog_detail", it) }
        }
        InstrumentationRegistry.getInstrumentation().sendStatus(2, status)
    }

    private fun mount(
        host: ActivityScenario<MainActivity>,
        fixture: Fixture,
        pickers: PickerResults,
        resolverOverride: ContentResolver? = null,
        beforeNativeOpenPublication: suspend () -> Unit = {}
    ) {
        host.onActivity { activity ->
            val storage = fixture.contextFor(activity, resolverOverride)
            activity.setContent {
                CompositionLocalProvider(
                    LocalContext provides storage,
                    LocalActivityResultRegistryOwner provides pickers
                ) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        PhotoEditorScreen(
                            recoverStandaloneRegular = true,
                            beforeNativeOpenPublication = beforeNativeOpenPublication
                        )
                    }
                }
            }
        }
    }

    private fun openCatalog() {
        tap("Options")
        compose.onNodeWithTag("workspace-command-open_catalog").performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag(Tags.PANEL).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun panelAction(tag: String) {
        val action = compose.onNodeWithTag(tag)
        if (!action.isDisplayed()) action.performScrollTo()
        action.assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun select(item: UUID) {
        compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.item(item))
        compose.onNodeWithTag(Tags.item(item)).assertIsDisplayed().performClick().assertIsSelected()
    }

    private fun tap(label: String) {
        awaitText(label)
        compose.onNodeWithText(label).assertIsDisplayed().performClick()
    }

    private fun awaitText(label: String) {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun deliver(pickers: PickerResults, contract: Class<*>, uri: Uri?) {
        compose.waitUntil(15_000) { pickers.pendingContract == contract }
        compose.runOnIdle { pickers.deliver(uri) }
    }

    private fun awaitNative(fixture: Fixture, condition: (NativeRegularState) -> Boolean): NativeRegularState {
        var match: NativeRegularState? = null
        compose.waitUntil(15_000) {
            match = fixture.native()?.takeIf(condition)
            match != null
        }
        return requireNotNull(match)
    }

    private class PickerResults(
        private val allowCatalogBackup: Boolean = false,
        private val expectedXmpName: String? = null,
        private val expectedPhotoExportTitle: String = "GZEditorPro_Edit.png",
        private val expectBayerDng: Boolean = false,
        private val expectCameraRaw: Boolean = false,
        private val expectMultipleCameraRaw: Boolean = false
    ) : ActivityResultRegistryOwner {
        private val cameraRawMimeTypes = listOf("image/x-nikon-nef", "image/nef", "image/x-canon-cr2", "image/cr2",
            "image/x-sony-arw", "image/arw", "application/octet-stream")
        @Volatile var pendingContract: Class<*>? = null
            private set
        private var code: Int? = null
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?
            ) {
                check(code == null)
                when (contract) {
                    is ActivityResultContracts.OpenDocument -> {
                        val types = (input as Array<*>).toList()
                        when {
                            allowCatalogBackup && RegularCatalogBackupIo.MIME in types ->
                                assertEquals(listOf(RegularCatalogBackupIo.MIME, "application/octet-stream"), types)
                            expectedXmpName != null -> assertEquals(listOf(RegularCatalogXmp.MIME, "application/xmp+xml",
                                "application/xml", "text/xml", "application/octet-stream"), types)
                            expectBayerDng -> assertEquals(listOf("image/x-adobe-dng", "image/dng", "image/tiff",
                                "application/octet-stream"), types)
                            expectCameraRaw -> assertEquals(cameraRawMimeTypes, types)
                            else -> assertEquals(listOf("image/jpeg", "image/png", "image/tiff"), types)
                        }
                    }
                    is ActivityResultContracts.OpenMultipleDocuments -> {
                        val mimeTypes = if (expectMultipleCameraRaw) cameraRawMimeTypes
                            else listOf("image/jpeg", "image/png", "image/tiff")
                        assertEquals(mimeTypes, (input as Array<*>).toList())
                    }
                    is ActivityResultContracts.CreateDocument -> {
                        val intent = contract.createIntent(InstrumentationRegistry.getInstrumentation().targetContext, input as String)
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        if (allowCatalogBackup) {
                            assertEquals(RegularCatalogBackupIo.NAME, input)
                            assertEquals(RegularCatalogBackupIo.MIME, intent.type)
                        } else {
                            assertEquals(requireNotNull(expectedXmpName), input)
                            assertEquals(RegularCatalogXmp.MIME, intent.type)
                        }
                    }
                    is ActivityResultContracts.PickVisualMedia -> Unit
                    is ActivityResultContracts.StartActivityForResult -> {
                        val intent = input as Intent
                        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                        assertEquals("image/png", intent.type)
                        assertEquals(expectedPhotoExportTitle, intent.getStringExtra(Intent.EXTRA_TITLE))
                    }
                    else -> error("Unexpected picker " + contract.javaClass.name)
                }
                code = requestCode
                pendingContract = contract.javaClass
            }
        }

        fun deliverMultiple(uris: List<Uri>) {
            val launch = requireNotNull(code)
            code = null
            pendingContract = null
            val data = uris.firstOrNull()?.let { first ->
                val context = InstrumentationRegistry.getInstrumentation().targetContext
                val clip = ClipData.newUri(context.contentResolver, "Selected photos", first)
                uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                Intent().apply { clipData = clip }
            }
            activityResultRegistry.dispatchResult(launch,
                if (data == null) Activity.RESULT_CANCELED else Activity.RESULT_OK, data)
        }

        fun deliver(uri: Uri?) {
            val launch = requireNotNull(code)
            code = null
            pendingContract = null
            activityResultRegistry.dispatchResult(launch, if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK,
                uri?.let { Intent().setData(it) })
        }
    }

    private class Fixture(private val target: Context) : Closeable {
        private val root = Files.createTempDirectory(target.cacheDir.toPath(), "regular-catalog-route-").toFile()
        private val files = File(root, "files").apply { check(mkdir()) }
        private val cache = File(root, "cache").apply { check(mkdir()) }
        private val preferences = Collections.synchronizedSet(mutableSetOf<String>())
        private val owned = ArrayList<Uri>()
        private var privateCatalogDocuments: File? = null
        private var precisionCatalogDocuments: File? = null
        private val resolver = target.contentResolver
        private val storage = contextFor(target)
        private val nativeStore = NativeWorkStore(storage)

        fun contextFor(base: Context, resolverOverride: ContentResolver? = null): Context = object : ContextWrapper(base) {
            override fun getContentResolver(): ContentResolver = resolverOverride ?: super.getContentResolver()
            override fun getFilesDir(): File = files
            override fun getCacheDir(): File = cache
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val scoped = root.name + "-" + name
                preferences += scoped
                return super.getSharedPreferences(scoped, mode)
            }
        }

        fun createMedia(bytes: ByteArray): Uri {
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "gz-catalog-" + UUID.randomUUID() + ".png")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }))
            owned += uri
            replace(uri, bytes)
            return uri
        }

        fun createPrivateCatalogDocument(name: String, bytes: ByteArray): Uri {
            val directory = privateCatalogDocuments ?: run {
                val providerRoot = File(target.filesDir, "collage-package-sources-v1")
                check(providerRoot.mkdirs() || providerRoot.isDirectory)
                Files.createTempDirectory(providerRoot.toPath(), "gz-catalog-description-").toFile()
                    .also { privateCatalogDocuments = it }
            }
            val file = File(directory, name).apply { writeBytes(bytes) }
            return FileProvider.getUriForFile(target, "${target.packageName}.nativework", file)
        }

        fun createPrecisionCatalogDocument(name: String, bytes: ByteArray): Uri {
            val directory = precisionCatalogDocuments ?: run {
                val providerRoot = File(target.filesDir, "regular-hdr-v1")
                check(providerRoot.mkdirs() || providerRoot.isDirectory)
                Files.createTempDirectory(providerRoot.toPath(), "catalog-precision-").toFile()
                    .also { precisionCatalogDocuments = it }
            }
            val file = File(directory, name).apply { writeBytes(bytes) }
            return FileProvider.getUriForFile(target, "${target.packageName}.hdrmerge", file)
        }

        fun parkPrecisionCatalogDocument(name: String, retainedName: String): Uri {
            val directory = requireNotNull(precisionCatalogDocuments)
            val retained = File(directory, retainedName)
            Files.move(File(directory, name).toPath(), retained.toPath())
            return FileProvider.getUriForFile(target, target.packageName + ".hdrmerge", retained)
        }

        fun createCatalogDownload(
            role: String, bytes: ByteArray, xmp: Boolean = false,
            extension: String = if (xmp) "xmp" else "png",
            mime: String = if (xmp) "application/rdf+xml" else "image/png"
        ): Uri {
            val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-catalog-$role-${UUID.randomUUID()}.$extension")
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }))
            owned += uri
            replace(uri, bytes)
            return uri
        }

        fun removeMedia(uri: Uri) {
            check(uri in owned)
            assertEquals(1, resolver.delete(uri, null, null))
            check(owned.remove(uri))
        }

        fun replace(uri: Uri, bytes: ByteArray) {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        }

        fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

        fun pendingExport(): PendingExport? = PendingExportJournal(storage.filesDir).read(ExportWorkspace.PHOTO)

        fun catalog(): RegularCatalog = verifiedCatalogSnapshot().catalog

        fun verifiedCatalogSnapshot(): RegularCatalogStore.Snapshot = runBlocking {
            durableStep("reading the Regular catalog") { catalogSnapshot() }
        }

        fun changeCatalog(change: (RegularCatalog) -> RegularCatalog.Update) = runBlocking {
            durableStep("committing the independent Regular catalog mutation") {
                val current = catalogSnapshot()
                val next = change(current.catalog) as RegularCatalog.Update.Accepted
                val result = RegularCatalogStore(storage).commit(current.identity, next.catalog)
                check(result is RegularCatalogStore.Result.Ok) { "Catalog CAS failed: " + result }
            }
        }

        private suspend fun catalogSnapshot(): RegularCatalogStore.Snapshot {
            val result = RegularCatalogStore(storage).load()
            return (result as? RegularCatalogStore.Result.Ok)?.value ?: error("Catalog read failed: " + result)
        }

        fun nativeRef(): NativeWorkRef? = runBlocking { nativeCatalog().active?.ref }

        private suspend fun nativeCatalog() = durableStep("recovering the native work catalog") {
            val current = nativeStore.recover()
            (current as? NativeWorkResult.Ok)?.value ?: error("Native read failed: " + current)
        }

        fun native(): NativeRegularState? = runBlocking {
            val ref = nativeCatalog().active?.ref ?: return@runBlocking null
            val manifest = durableStep("reading the active native work manifest " + ref) { nativeStore.load(ref) }
            when (val loaded = manifest) {
                is NativeWorkResult.Ok -> loaded.value.state.regular
                is NativeWorkResult.Failed -> {
                    check(loaded.reason == NativeWorkFailure.STALE)
                    null
                }
            }
        }

        private suspend fun <T> durableStep(label: String, block: suspend () -> T): T = try {
            withTimeout(15_000L) { block() }
        } catch (timeout: TimeoutCancellationException) {
            throw AssertionError("Timed out while " + label, timeout)
        }

        override fun close() {
            privateCatalogDocuments?.let { check(it.deleteRecursively()) }
            precisionCatalogDocuments?.let { check(it.deleteRecursively()) }
            owned.forEach { resolver.delete(it, null, null) }
            synchronized(preferences) { preferences.forEach { target.deleteSharedPreferences(it) } }
            root.deleteRecursively()
        }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun classicIptcJpeg(
        caption: String? = null,
        credit: String? = null,
        headline: String? = null,
        repeatedCredit: Boolean = false,
        keywords: List<ByteArray> = emptyList(),
        byLines: List<String> = emptyList(),
        copyrights: List<String> = emptyList(),
        objectNames: List<ByteArray> = emptyList()
    ): ByteArray {
        fun data(write: DataOutputStream.() -> Unit): ByteArray =
            ByteArrayOutputStream().also { output -> DataOutputStream(output).use(write) }.toByteArray()

        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val jpeg = try {
            bitmap.eraseColor(0xff516283.toInt())
            ByteArrayOutputStream().also {
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it))
            }.toByteArray()
        } finally {
            bitmap.recycle()
        }

        val iim = data {
            fun dataset(record: Int, field: Int, value: ByteArray) {
                writeByte(0x1c)
                writeByte(record)
                writeByte(field)
                writeShort(value.size)
                write(value)
            }
            dataset(1, 90, byteArrayOf(0x1b, 0x25, 0x47))
            for (objectName in objectNames) dataset(2, 5, objectName)
            for (keyword in keywords) dataset(2, 25, keyword)
            for (byLine in byLines) dataset(2, 80, byLine.encodeToByteArray())
            headline?.let { dataset(2, 105, it.encodeToByteArray()) }
            credit?.let { dataset(2, 110, it.encodeToByteArray()) }
            if (repeatedCredit) dataset(2, 110, "Other credit".encodeToByteArray())
            for (copyright in copyrights) dataset(2, 116, copyright.encodeToByteArray())
            caption?.let { dataset(2, 120, it.encodeToByteArray()) }
        }
        val photoshop = data {
            fun resource(id: Int, name: String, value: ByteArray) {
                writeBytes("8BIM")
                writeShort(id)
                writeByte(name.length)
                writeBytes(name)
                if (name.length % 2 == 0) writeByte(0)
                writeInt(value.size)
                write(value)
                if (value.size % 2 == 1) writeByte(0)
            }
            writeBytes("Photoshop 3.0\u0000")
            resource(0x0fab, "", byteArrayOf(0x1c, 0x01, 0x02))
            resource(0x0404, "IPTC", iim)
        }
        val xmp = ("http://ns.adobe.com/xap/1.0/\u0000" + """
            <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                xmlns:p="http://ns.adobe.com/photoshop/1.0/">
                <rdf:Description rdf:about="" p:Credit="Different embedded XMP credit"/>
            </rdf:RDF>
        """.trimIndent()).encodeToByteArray()

        val exif = data {
            writeBytes("Exif\u0000\u0000")
            writeBytes("MM")
            writeShort(42)
            writeInt(8)
            writeShort(2)
            val make = "GZ Fixture\u0000".encodeToByteArray()
            writeShort(0x010f)
            writeShort(2)
            writeInt(make.size)
            writeInt(38)
            writeShort(0x0112)
            writeShort(3)
            writeInt(1)
            writeShort(6)
            writeShort(0)
            writeInt(0)
            write(make)
        }

        return data {
            fun segment(marker: Int, value: ByteArray) {
                writeShort(marker)
                writeShort(value.size + 2)
                write(value)
            }
            val initialOffset = if (jpeg[2] == 0xff.toByte() && jpeg[3] == 0xe0.toByte()) {
                4 + ((jpeg[4].toInt() and 255) shl 8) + (jpeg[5].toInt() and 255)
            } else 2
            write(jpeg, 0, initialOffset)
            segment(0xffe1, exif)
            segment(0xffe1, xmp)
            segment(0xffed, photoshop)
            write(jpeg, initialOffset, jpeg.size - initialOffset)
        }
    }

    private fun png(depth: Int, seed: Int, stored: Boolean = false): ByteArray {
        val compressed = ByteArrayOutputStream()
        val deflater = Deflater(if (stored) Deflater.NO_COMPRESSION else Deflater.DEFAULT_COMPRESSION)
        try {
            DataOutputStream(DeflaterOutputStream(compressed, deflater)).use { pixels ->
                repeat(2) { y ->
                    pixels.writeByte(0)
                    repeat(3) { x ->
                        repeat(3) { channel ->
                            val value = seed + x * 11 + y * 19 + channel * 53
                            if (depth == 8) pixels.writeByte(value) else pixels.writeShort(value * 257)
                        }
                    }
                }
            }
        } finally {
            deflater.end()
        }
        val result = ByteArrayOutputStream()
        DataOutputStream(result).use { writer ->
            writer.write(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10))
            val header = ByteArrayOutputStream()
            DataOutputStream(header).use {
                it.writeInt(3)
                it.writeInt(2)
                it.write(byteArrayOf(depth.toByte(), 2, 0, 0, 0))
            }
            chunk(writer, "IHDR", header.toByteArray())
            chunk(writer, "IDAT", compressed.toByteArray())
            chunk(writer, "IEND", byteArrayOf())
        }
        return result.toByteArray()
    }

    private fun chunk(writer: DataOutputStream, tag: String, data: ByteArray) {
        val bytes = tag.toByteArray(Charsets.US_ASCII)
        writer.writeInt(data.size)
        writer.write(bytes)
        writer.write(data)
        writer.writeInt(CRC32().apply { update(bytes); update(data) }.value.toInt())
    }
}

internal fun assertCatalogGrayAlphaPng16MinusOneEv(bytes: ByteArray) {
    // Independent IEC sRGB transfer after halving linear light. Alpha remains in source units.
    val expected = intArrayOf(
        23_644, 23_644, 23_644, 12_345, 23_646, 23_646, 23_646, 12_346, 38_053, 38_053, 38_053, 54_321,
        160, 160, 160, 32_769, 161, 161, 161, 65_535, 29_062, 29_062, 29_062, 1
    )
    val actual = independentlyReadProfilePng16(bytes)
    assertEquals(expected.size, actual.size)
    for (index in expected.indices) {
        if (index % 4 == 3) assertEquals("straight alpha sample $index", expected[index], actual[index])
        else assertEquals("gray RGB sample $index", expected[index].toDouble(), actual[index].toDouble(), 1.0)
    }
    assertTrue("Gray levels within one 8-bit code must stay distinct", actual[0] != actual[4])
}
