package com.greenezone.gzphotoeditor

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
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
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTouchInput
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.greenezone.gzphotoeditor.AndroidRegularBatchRunnerTest.Fixture
import com.greenezone.gzphotoeditor.AndroidRegularBatchRunnerTest.MediaDocuments
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.RegularBatchExport
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Failure
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Phase
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import com.greenezone.gzphotoeditor.editor.RegularCatalogStore
import com.greenezone.gzphotoeditor.ui.LocalRegularBatchRunnerFactory
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.RegularBatchRunner
import com.greenezone.gzphotoeditor.ui.RegularCatalogPanelTags as Tags
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@LargeTest
class AndroidRegularBatchOwnerAtScaleTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun catalogSelectsOneHundredAndResumesTwoHundredExportsAfterStoragePause() = runBlocking {
        Fixture().use { fixture ->
            val inputs = fixture.catalog(101)
            val id = UUID.randomUUID()
            val baseline = snapshot(fixture.catalogStore)
            val excluded = requireNotNull(baseline.catalog.item(inputs.targets.last().itemId))
            val flagged = baseline.catalog.updateItem(excluded.id, excluded.version,
                excluded.metadata.copy(flag = RegularCatalog.Flag.PICKED)) as RegularCatalog.Update.Accepted
            val smart = flagged.catalog.createSmartCollection(id, "100 selected photos",
                RegularCatalog.SmartRule(flag = RegularCatalog.Flag.UNFLAGGED)) as RegularCatalog.Update.Accepted
            assertTrue(fixture.catalogStore.commit(baseline.identity, smart.catalog) is RegularCatalogStore.Result.Ok)
            val exactCatalog = snapshot(fixture.catalogStore)
            val included = exactCatalog.catalog.query(RegularCatalog.Query(collectionId = id))
            assertEquals(100, included.size)
            assertEquals(101, exactCatalog.catalog.sourceCount)
            assertTrue(included.none { it.id == excluded.id })

            val docs = MediaDocuments(fixture)
            val lowSpace = AtomicBoolean(true)
            val makeRunner: (Context) -> RegularBatchRunner = { context ->
                RegularBatchRunner(context, docs) { path ->
                    if (lowSpace.get() && docs.writeCalls >= 2) 0L else path.usableSpace
                }
            }
            val tree = Uri.parse("content://media/tree/batch")
            val blockedSource = inputs.targets.indexOfFirst { it.itemId == included[1].id }
            check(blockedSource >= 0)
            // If preparation reads the next changed source instead of respecting the storage pause,
            // it will report SOURCE_CHANGED rather than a retryable storage failure.
            fixture.replace(inputs.uris[blockedSource], inputs.sourceBytes.last())
            val paused = ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch(id)
                tap("PNG + JPEG")
                await("Original size · 0 selected · 0 files")
                tap("Select all shown")
                await("Original size · 100 selected · 200 files")
                tap("Choose output folder…")
                deliver(picker, null)
                assertNull(makeRunner(fixture.storage).active())
                assertEquals(0, docs.createCalls)

                tap("Choose output folder…")
                deliver(picker, tree)
                await("2 of 200 verified", 90_000)
                await("Retry storage and resume").assertIsDisplayed().assertIsEnabled()
                requireNotNull(makeRunner(fixture.storage).active()).job.also {
                    checkpoint("paused after two actual publications")
                }
            }
            assertEquals(2, docs.writeCalls)
            assertEquals(2, docs.createCalls)
            assertEquals(1, docs.scopeClaims)
            assertTrue(paused.awaitingStorage)
            val firstOutputs = paused.items.first().outputs
            assertTrue(firstOutputs.all { it.phase == Phase.VERIFIED && it.publication != null })
            assertEquals(included.map { it.id }, paused.items.map { it.id })
            val stopped = paused.items[1].outputs.first()
            assertEquals(Phase.FAILED, stopped.phase)
            assertEquals(Failure.LOW_STORAGE, stopped.failure)
            assertTrue(stopped.attempts.isEmpty())
            assertNull(stopped.stage)
            assertTrue(paused.items.drop(1).flatMap { it.outputs }.filterNot { it == stopped }.all {
                it.phase == Phase.PLANNED && it.attempts.isEmpty() && it.stage == null
            })
            fixture.replace(inputs.uris[blockedSource], inputs.sourceBytes[blockedSource])

            ActivityScenario.launch(MainActivity::class.java).use { host ->
                val picker = FolderPicker()
                mount(host, fixture, picker, makeRunner)
                openBatch(id)
                await("2 of 200 verified")
                await("Retry storage and resume").assertIsDisplayed().assertIsEnabled()
                assertEquals(paused.snapshot, requireNotNull(makeRunner(fixture.storage).active()).job.snapshot)
                assertEquals(2, docs.writeCalls)
                assertEquals(2, docs.createCalls)
                lowSpace.set(false)
                checkpoint("fresh Activity resumed the existing saved batch")
                tap("Retry storage and resume")
                await("200 of 200 verified", 960_000).assertIsDisplayed()
                checkpoint("all 200 outputs verified")
            }

            val completed = requireNotNull(makeRunner(fixture.storage).active()).job
            assertEquals(paused.jobId, completed.jobId)
            assertTrue(RegularBatchRunner.complete(completed))
            assertEquals(firstOutputs, completed.items.first().outputs)
            assertEquals(included.map { it.id }, completed.items.map { it.id })
            assertEquals(200, docs.createCalls)
            assertEquals(200, docs.writeCalls)
            assertEquals(1, docs.scopeClaims)
            val published = mutableSetOf<Uri>()
            val names = mutableSetOf<String>()
            for ((index, frozen) in completed.items.withIndex()) {
                val item = included[index]
                assertEquals(item.version, frozen.version)
                assertEquals(item.head.id, frozen.revisionId)
                assertEquals(item.head.recipe, frozen.recipe)
                assertEquals(exactCatalog.catalog.sourceAsset(item.sourceAssetId), frozen.source)
                assertEquals(listOf(ImageExportFormat.PNG, ImageExportFormat.JPEG),
                    frozen.outputs.map { it.plan.settings.format })
                for (output in frozen.outputs) {
                    assertEquals(Phase.VERIFIED, output.phase)
                    assertEquals(1, output.attempts.size)
                    assertTrue(names.add(output.plan.fileName))
                    val proof = requireNotNull(output.publication)
                    assertEquals(tree.toString(), proof.destination.scopeUri)
                    val uri = Uri.parse(proof.destination.uri)
                    assertTrue(published.add(uri))
                    assertEquals(docs.created.getValue(output.plan.id), uri)
                    val bytes = fixture.read(uri)
                    assertEquals(RegularBatchExport.Bytes(sha256(bytes), bytes.size.toLong()), proof.independentlyRead)
                    val header = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, header)
                    assertEquals(3, header.outWidth)
                    assertEquals(2, header.outHeight)
                    assertEquals(output.plan.mime, header.outMimeType)
                }
            }
            assertEquals(200, published.size)
            assertEquals(200, names.size)
            assertEquals(exactCatalog.identity, snapshot(fixture.catalogStore).identity)
            inputs.uris.forEachIndexed { index, uri ->
                assertArrayEquals("Original source $index", inputs.sourceBytes[index], fixture.read(uri))
            }
        }
    }

    private fun mount(
        host: ActivityScenario<MainActivity>,
        fixture: Fixture,
        picker: FolderPicker,
        makeRunner: (Context) -> RegularBatchRunner
    ) {
        host.onActivity { activity ->
            val storage = fixture.contextFor(activity)
            activity.setContent {
                CompositionLocalProvider(
                    LocalContext provides storage,
                    LocalActivityResultRegistryOwner provides picker,
                    LocalRegularBatchRunnerFactory provides makeRunner
                ) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        PhotoEditorScreen(recoverStandaloneRegular = true)
                    }
                }
            }
        }
    }

    private fun openBatch(collectionId: UUID) {
        tap("Options")
        tap("Catalog…")
        compose.waitUntil(15_000) { compose.onNodeWithTag(Tags.PANEL).isDisplayed() }
        touchTag(Tags.FILTER)
        compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.collection(collectionId))
        touchTag(Tags.collection(collectionId))
        tap("Batch export…")
        compose.waitUntil(15_000) { compose.onNodeWithTag("regular-batch-panel").isDisplayed() }
    }

    private fun touchTag(tag: String) {
        val node = compose.onNodeWithTag(tag)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun await(label: String, timeoutMillis: Long = 15_000): SemanticsNodeInteraction {
        compose.waitUntil(timeoutMillis) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        return compose.onNodeWithText(label)
    }

    private fun tap(label: String) {
        val node = await(label)
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun deliver(picker: FolderPicker, uri: Uri?) {
        compose.waitUntil(15_000) { picker.pending != null }
        compose.runOnIdle { picker.deliver(uri) }
    }

    private class FolderPicker : ActivityResultRegistryOwner {
        @Volatile var pending: Int? = null
            private set
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?
            ) {
                check(contract is ActivityResultContracts.OpenDocumentTree && input == null && pending == null)
                pending = requestCode
            }
        }

        fun deliver(uri: Uri?) {
            val code = checkNotNull(pending)
            pending = null
            check(activityResultRegistry.dispatchResult(code, uri))
        }
    }

    private suspend fun snapshot(store: RegularCatalogStore): RegularCatalogStore.Snapshot =
        (store.read() as RegularCatalogStore.Result.Ok).snapshot

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun checkpoint(message: String) { Log.i("RegularBatchOwnerScale", message) }
}
