package com.greenezone.gzphotoeditor

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.RegularCatalog
import com.greenezone.gzphotoeditor.ui.RegularCatalogCollectionTarget
import com.greenezone.gzphotoeditor.ui.RegularCatalogItemTarget
import com.greenezone.gzphotoeditor.ui.RegularCatalogPanel
import com.greenezone.gzphotoeditor.ui.RegularCatalogPanelActions
import com.greenezone.gzphotoeditor.ui.RegularCatalogPanelTags as Tags
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidRegularCatalogPanelTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun panelReachesTheHundredthItemAndSelectionDoesNotOpenTheEditor() {
        var catalog = RegularCatalog.empty()
        for (i in 0 until 100) {
            val key = 1000L + i * 3
            catalog = accept(catalog.importOriginal(asset(key), id(key + 1), id(key + 2), "Photo " + (i + 1)))
        }
        val host = Host(catalog)
        withPanel(host) {
            click(Tags.IMPORT)
            click(Tags.ADD_CURRENT)
            val last = id(1_298)
            select(last)
            compose.onNodeWithTag(Tags.item(last)).assertIsSelected()
            compose.runOnIdle {
                assertEquals(1, host.importCount)
                assertEquals(1, host.addCurrentCount)
                assertEquals(last, host.selectedItem)
                assertTrue(host.openedItems.isEmpty())
                assertTrue(host.openedSources.isEmpty())
                assertEquals(100, host.catalog.itemCount)
            }
            click(Tags.OPEN_EDITS)
            compose.runOnIdle {
                assertEquals(listOf(RegularCatalogItemTarget(last, 1, id(1297), id(1299))), host.openedItems)
            }
            compose.onNodeWithTag(Tags.CLOSE).assertIsEnabled().performClick()
            compose.runOnIdle { assertEquals(1, host.closeCount) }
        }
    }

    @Test fun copyAndOriginalActionsUseProvenLineageAndRemovalOnlyChangesTheCollection() {
        val asset = asset(1)
        var catalog = accept(RegularCatalog.empty().importOriginal(asset, id(2), id(3), "First photo"))
        catalog = accept(catalog.importOriginal(asset, id(4), id(5), "Second photo"))
        catalog = accept(catalog.virtualCopy(id(4), 1, id(6), id(7), "Review copy"))
        catalog = accept(catalog.createCollection(id(8), "Portfolio"))
        catalog = accept(catalog.setMembership(id(8), 1, id(4), true))
        catalog = accept(catalog.setMembership(id(8), 2, id(6), true))
        val host = Host(catalog)
        withPanel(host) {
            select(id(2))
            compose.onNodeWithTag(Tags.item(id(2))).assert(hasText("Original item"))
            select(id(4))
            compose.onNodeWithTag(Tags.item(id(4))).assert(hasText("Original item"))
            click(Tags.OPEN_EDITS)
            select(id(6))
            compose.onNodeWithTag(Tags.item(id(6))).assert(hasText("Virtual copy of Second photo"))
            click(Tags.OPEN_ORIGINAL)
            click(Tags.OPEN_EDITS)
            compose.runOnIdle {
                assertEquals(listOf(
                    RegularCatalogItemTarget(id(4), 1, id(1), id(5)),
                    RegularCatalogItemTarget(id(6), 1, id(1), id(7))
                ), host.openedItems)
                assertEquals(listOf(RegularCatalogItemTarget(id(6), 1, id(1), id(7))), host.openedSources)
            }

            click(Tags.RENAME)
            enterName("Print variation")
            click(Tags.SUBMIT_NAME)
            compose.runOnIdle {
                assertEquals(RegularCatalogItemTarget(id(6), 1, id(1), id(7)), host.renamed.single())
                assertEquals("Print variation", host.catalog.item(id(6))?.metadata?.name)
            }
            click(Tags.COPY)
            enterName("Customer proof")
            click(Tags.SUBMIT_NAME)
            compose.runOnIdle {
                assertEquals(RegularCatalogItemTarget(id(6), 2, id(1), id(7)), host.copied.single())
                assertEquals(RegularCatalog.ItemOrigin.VirtualCopy(id(6)), host.catalog.item(id(100))?.origin)
                assertEquals("Customer proof", host.catalog.item(id(100))?.metadata?.name)
                assertEquals(1, host.catalog.sourceCount)
            }

            filter(id(8))
            select(id(6))
            click(Tags.REMOVE_MEMBERSHIP)
            compose.onNodeWithTag(Tags.item(id(6))).assertDoesNotExist()
            compose.runOnIdle {
                assertEquals(listOf(
                    RegularCatalogItemTarget(id(6), 2, id(1), id(7)) to RegularCatalogCollectionTarget(id(8), 3)
                ), host.removed)
                assertEquals(setOf(id(4)), host.catalog.collection(id(8))?.itemIds)
                assertEquals(id(1), host.catalog.item(id(6))?.sourceAssetId)
                assertEquals(4, host.catalog.itemCount)
                assertEquals(asset, host.catalog.sourceAsset(id(1)))
            }
            filter(null)
            select(id(6))
            compose.onNodeWithTag(Tags.item(id(6))).assert(hasText("Print variation"))
            select(id(100))
            compose.onNodeWithTag(Tags.item(id(100))).assert(hasText("Virtual copy of Print variation"))
        }
    }

    @Test fun changingSelectedVersionInvalidatesAnInlineDraftAndBusyDisablesMutations() {
        val catalog = accept(RegularCatalog.empty().importOriginal(asset(1), id(2), id(3), "Before"))
        val host = Host(catalog)
        host.selectedItem = id(2)
        withPanel(host) {
            click(Tags.RENAME)
            enterName("Obsolete draft")
            compose.runOnIdle {
                host.catalog = accept(host.catalog.renameItem(id(2), 1, "New version"))
            }
            compose.onNodeWithTag(Tags.NAME).assertDoesNotExist()
            compose.onNodeWithTag(Tags.item(id(2))).assert(hasText("New version"))
            compose.runOnIdle { host.busy = true }
            for (tag in listOf(Tags.IMPORT, Tags.ADD_CURRENT, Tags.CLOSE, Tags.OPEN_EDITS, Tags.RENAME, Tags.COPY)) {
                compose.onNodeWithTag(tag).assertIsNotEnabled()
            }
            compose.onNodeWithText("Working…").assertExists()
            compose.runOnIdle {
                assertTrue(host.renamed.isEmpty())
                assertEquals(2L, host.catalog.item(id(2))?.version)
            }
        }
    }

    @Test fun copyConfirmationAndTypingStayReachableAtCompactWidthAndDoubleFontScale() {
        val catalog = accept(RegularCatalog.empty().importOriginal(asset(1), id(2), id(3), "Original photo"))
        val host = Host(catalog)
        host.selectedItem = id(2)
        withPanel(host, fontScale = 2f) {
            click(Tags.COPY)
            val input = compose.onNodeWithTag(Tags.NAME).assertIsDisplayed()
            input.performTouchInput { click(center) }
            input.performTextReplacement("Named copy")
            val submit = compose.onNodeWithTag(Tags.SUBMIT_NAME).assertIsDisplayed().assertIsEnabled()
            submit.performTouchInput { click(center) }
            compose.onNodeWithTag(Tags.NAME).assertDoesNotExist()
            compose.runOnIdle {
                assertEquals(listOf(RegularCatalogItemTarget(id(2), 1, id(1), id(3))), host.copied)
                val copy = requireNotNull(host.catalog.item(id(100)))
                assertEquals("Named copy", copy.metadata.name)
                assertEquals(RegularCatalog.ItemOrigin.VirtualCopy(id(2)), copy.origin)
                assertEquals("Original photo", host.catalog.item(id(2))?.metadata?.name)
            }
        }
    }

    private class Host(initial: RegularCatalog) {
        var catalog by mutableStateOf(initial)
        var selectedItem by mutableStateOf<UUID?>(null)
        var selectedCollection by mutableStateOf<UUID?>(null)
        var busy by mutableStateOf(false)
        var importCount = 0
        var addCurrentCount = 0
        var closeCount = 0
        val openedItems = mutableListOf<RegularCatalogItemTarget>()
        val openedSources = mutableListOf<RegularCatalogItemTarget>()
        val renamed = mutableListOf<RegularCatalogItemTarget>()
        val copied = mutableListOf<RegularCatalogItemTarget>()
        val removed = mutableListOf<Pair<RegularCatalogItemTarget, RegularCatalogCollectionTarget>>()

        val actions = RegularCatalogPanelActions(
            onClose = { closeCount++ },
            onImportPhotos = { importCount++ },
            onSelectItem = { selectedItem = it },
            onSelectCollection = { selectedCollection = it },
            onOpenItem = { openedItems += it },
            onOpenOriginal = { openedSources += it },
            onVirtualCopy = { target, name ->
                copied += target
                catalog = accept(catalog.virtualCopy(target.itemId, target.itemVersion, id(100), id(101), name))
            },
            onRename = { target, name ->
                renamed += target
                catalog = accept(catalog.renameItem(target.itemId, target.itemVersion, name))
            },
            onRemoveFromCollection = { target, collection ->
                removed += target to collection
                catalog = accept(catalog.setMembership(collection.collectionId, collection.collectionVersion,
                    target.itemId, false))
            },
            onAddCurrentPhoto = { addCurrentCount++ }
        )
    }

    private fun select(id: UUID) {
        val tag = Tags.item(id)
        compose.onNodeWithTag(Tags.LIST).performScrollToKey(tag)
        compose.onNodeWithTag(tag).assertIsDisplayed().performClick()
    }

    private fun filter(id: UUID?) {
        compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.FILTER)
        click(Tags.FILTER)
        compose.onNodeWithTag(Tags.LIST).performScrollToKey(Tags.collection(id))
        compose.onNodeWithTag(Tags.collection(id)).assertIsDisplayed().performClick()
    }

    private fun enterName(name: String) {
        compose.onNodeWithTag(Tags.NAME).performScrollTo().performTextReplacement(name)
    }

    private fun click(tag: String) {
        val node = compose.onNodeWithTag(tag)
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun withPanel(host: Host, fontScale: Float? = null, test: () -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale ?: density.fontScale)) {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                                RegularCatalogPanel(host.catalog, host.selectedItem, host.selectedCollection, host.actions,
                                    modifier = Modifier.width(320.dp), busy = host.busy)
                            }
                        }
                    }
                }
            }
            compose.onNodeWithTag(Tags.PANEL).assertIsDisplayed()
            test()
        }
    }

    private companion object {
        fun id(value: Long): UUID = UUID(0, value)

        fun asset(value: Long) = RegularCatalog.SourceAsset(
            id(value), "content://catalog-panel.fixture/photo/" + value,
            value.toString(16).padStart(64, '0'), 512 + value
        )

        fun accept(update: RegularCatalog.Update): RegularCatalog = (update as RegularCatalog.Update.Accepted).catalog
    }
}
