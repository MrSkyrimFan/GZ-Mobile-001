package com.greenezone.gzphotoeditor.editor

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class RegularCatalogTest {
    @Test fun sourceIdentityIsNormalizedAndCannotBeReboundOrPartiallyImported() {
        val empty = RegularCatalog.empty()
        val original = asset(1, "CONTENT://catalog.fixture/album/./original?ref=A%2FB")
        val state = accepted(empty.importOriginal(original, id(2), id(3), "  Original  "))
        val source = requireNotNull(state.sourceAsset(id(1)))
        assertEquals("content://catalog.fixture/album/./original?ref=A%2FB", source.uri)
        assertEquals(original.sha256, source.sha256)
        assertEquals(original.byteLength, source.byteLength)
        assertEquals("Original", state.item(id(2))?.metadata?.name)
        assertEquals(0, empty.sourceCount)
        assertEquals(0, empty.itemCount)

        for (different in listOf(
            original.copy(sha256 = "a".repeat(64)),
            original.copy(byteLength = original.byteLength + 1),
            original.copy(uri = "content://catalog.fixture/album/replacement?ref=A%2FB"),
            original.copy(uri = "content://catalog.fixture/album/original?ref=A%2FB")
        )) {
            rejected(RegularCatalog.Rejection.SOURCE_CONFLICT, state.importOriginal(different, id(4), id(5), "Other"))
        }
        for (broken in listOf(
            asset(17, "file:///source.png"),
            asset(17, "content:/no-authority"),
            asset(17, "content://catalog.fixture/path#fragment"),
            asset(17, "content://catalog.fixture/broken path"),
            asset(17).copy(sha256 = "ABC"),
            asset(17).copy(byteLength = 0)
        )) {
            rejected(RegularCatalog.Rejection.INVALID_SOURCE, state.importOriginal(broken, id(4), id(5), "Other"))
        }
        rejected(RegularCatalog.Rejection.ID_COLLISION, state.importOriginal(asset(6), id(2), id(5), "Duplicate item"))
        rejected(RegularCatalog.Rejection.INVALID_ID, state.importOriginal(asset(0), id(4), id(5), "Nil source"))
        rejected(RegularCatalog.Rejection.INVALID_RECIPE,
            state.importOriginal(asset(6), id(4), id(5), "Lossy edit", exposure(99f)))
        assertNull(state.sourceAsset(id(6)))
        assertNull(state.item(id(4)))
        assertEquals(source, state.sourceAsset(id(1)))
        assertEquals(1, state.sourceCount)
        assertEquals(1, state.itemCount)

        val exact = accepted(state.importOriginal(original, id(4), id(5), "Same source, another item"))
        assertEquals(1, exact.sourceCount)
        assertEquals(2, exact.itemCount)
        assertEquals(id(1), exact.item(id(4))?.sourceAssetId)
        assertEquals(id(5), exact.item(id(4))?.head?.id)
    }

    @Test fun taggedTiffSyncUsesCompatibleWorkingProfilesAndKeepsSourceAnchoredEdits() {
        val donor = asset(10).copy(tiff16 = RegularCatalog.Tiff16(3, 2, RegularWorkingProfile.SRGB))
        val sameProfile = asset(20).copy(png16Srgb = RegularCatalog.Png16Srgb(5, 4))
        val differentProfile = asset(30).copy(tiff16 = RegularCatalog.Tiff16(3, 2, RegularWorkingProfile.DISPLAY_P3))
        val donorEdits = exposure(-1f).copy(precisionWhiteBalance = RegularWhiteBalanceEdits(warmth = .5f))
        val targetEdits = EditDocument(precisionWhiteBalance = RegularWhiteBalanceEdits(warmth = -.25f))
        val one = accepted(RegularCatalog.empty().importOriginal(donor, id(11), id(12), "Donor", donorEdits))
        val two = accepted(one.importOriginal(sameProfile, id(21), id(22), "Compatible", targetEdits))
        val catalog = accepted(two.importOriginal(differentProfile, id(31), id(32), "Different", targetEdits))
        val donorItem = requireNotNull(catalog.item(id(11)))
        val compatibleItem = requireNotNull(catalog.item(id(21)))
        val incompatibleItem = requireNotNull(catalog.item(id(31)))
        val candidates = RegularCatalogAdjustments.candidates(catalog, donorItem).associate { it.item.id to it.compatible }
        assertEquals(mapOf(id(21) to true, id(31) to false), candidates)
        val from = RegularCatalogAdjustments.Anchor.of(donorItem)
        val compatible = RegularCatalogAdjustments.Destination(RegularCatalogAdjustments.Anchor.of(compatibleItem), id(23))
        val incompatible = RegularCatalogAdjustments.Destination(RegularCatalogAdjustments.Anchor.of(incompatibleItem), id(33))
        val light = setOf(RegularCatalogAdjustments.Scope.LIGHT)
        rejected(RegularCatalog.Rejection.INVALID_RECIPE,
            RegularCatalogAdjustments.sync(catalog, from, listOf(compatible, incompatible), light))
        assertEquals(compatibleItem, catalog.item(id(21)))
        val next = accepted(RegularCatalogAdjustments.sync(catalog, from, listOf(compatible), light))
        assertEquals(targetEdits.copy(grade = Grade(exposure = -1f)), next.item(id(21))?.head?.document())
        assertEquals(sameProfile, next.sourceAsset(id(20)))
        assertEquals(donorItem, next.item(id(11)))
        assertEquals(incompatibleItem, next.item(id(31)))

        val whiteBalance = setOf(RegularCatalogAdjustments.Scope.WHITE_BALANCE)
        assertTrue(RegularCatalogAdjustments.availableScopes(donor).containsAll(whiteBalance))
        assertFalse(RegularCatalogAdjustments.availableScopes(asset(40)).containsAll(whiteBalance))
        assertFalse(RegularCatalogAdjustments.availableScopes(
            asset(50).copy(bayerDng = RegularCatalog.BayerDng(3, 2))).containsAll(whiteBalance))
        rejected(RegularCatalog.Rejection.INVALID_RECIPE,
            RegularCatalogAdjustments.sync(catalog, from, listOf(compatible, incompatible), whiteBalance))
        assertEquals(compatibleItem, catalog.item(id(21)))
        val balanced = accepted(RegularCatalogAdjustments.sync(catalog, from, listOf(compatible), whiteBalance))
        assertEquals(targetEdits.copy(precisionWhiteBalance = donorEdits.precisionWhiteBalance),
            balanced.item(id(21))?.head?.document())
        assertEquals(listOf(compatibleItem.head), balanced.item(id(21))?.undo)
    }

    @Test fun virtualCopiesShareTheOriginalButOwnTheirRevisionsAndMetadata() {
        val source = RegularCatalog.empty().withOriginal(asset(1), id(2), id(3))
        val firstRevision = accepted(source.edit(id(2), 1, id(4), exposure(.25f)))
        val tagged = accepted(firstRevision.updateItem(id(2), 2,
            RegularCatalog.Metadata("Original", 4, RegularCatalog.Flag.PICKED, setOf("City"))))
        val copied = accepted(tagged.virtualCopy(id(2), 3, id(5), id(6), "Alternate"))
        val original = requireNotNull(copied.item(id(2)))
        val copy = requireNotNull(copied.item(id(5)))
        assertEquals(original.sourceAssetId, copy.sourceAssetId)
        assertEquals(RegularCatalog.ItemOrigin.Original, original.origin)
        assertEquals(RegularCatalog.ItemOrigin.VirtualCopy(id(2)), copy.origin)
        assertSame(tagged.sourceAsset(id(1)), copied.sourceAsset(id(1)))
        assertEquals(exposure(.25f), copy.head.document())
        assertEquals(id(6), copy.head.id)
        assertNotEquals(original.head.id, copy.head.id)
        assertEquals(1, original.undo.size)
        assertTrue(copy.undo.isEmpty())
        assertTrue(copy.redo.isEmpty())
        assertEquals(original.metadata.tags, copy.metadata.tags)
        assertEquals(4, copy.metadata.rating)
        assertEquals("Alternate", copy.metadata.name)

        val changed = accepted(copied.edit(id(5), 1, id(7), exposure(-.5f)))
        val renamed = accepted(changed.renameItem(id(5), 2, "Cooler alternate"))
        assertEquals(original, renamed.item(id(2)))
        assertEquals(exposure(-.5f), renamed.item(id(5))?.head?.document())
        assertEquals("Cooler alternate", renamed.item(id(5))?.metadata?.name)
        assertEquals(1, renamed.sourceCount)
        rejected(RegularCatalog.Rejection.STALE, renamed.virtualCopy(id(5), 1, id(8), id(9), "Stale copy"))
        rejected(RegularCatalog.Rejection.ID_COLLISION, renamed.virtualCopy(id(2), 3, id(8), id(4), "Reused revision"))
        assertNull(renamed.item(id(8)))
    }

    @Test fun virtualCopyCanStartWithCurrentEditsWithoutChangingItsSourceOrParent() {
        val source = RegularCatalog.empty().withOriginal(asset(1), id(2), id(3))
        val lineage = accepted(source.edit(id(2), 1, id(4), exposure(.25f)))
        val parent = requireNotNull(lineage.item(id(2)))
        val current = exposure(-.45f)
        val copied = accepted(lineage.virtualCopy(id(2), parent.version, id(5), id(6), "Current edit", current))
        val branch = requireNotNull(copied.item(id(5)))
        assertEquals(parent, copied.item(id(2)))
        assertEquals(RegularCatalog.ItemOrigin.VirtualCopy(parent.id), branch.origin)
        assertEquals(parent.sourceAssetId, branch.sourceAssetId)
        assertEquals(id(6), branch.head.id)
        assertEquals(current, branch.head.document())
        assertTrue(branch.undo.isEmpty())
        assertTrue(branch.redo.isEmpty())
        assertEquals(1, copied.sourceCount)
        rejected(RegularCatalog.Rejection.STALE,
            lineage.virtualCopy(id(2), 1, id(7), id(8), "Outdated", current))
        rejected(RegularCatalog.Rejection.INVALID_RECIPE,
            lineage.virtualCopy(id(2), parent.version, id(7), id(8), "Invalid", exposure(99f)))
        assertNull(lineage.item(id(7)))
        assertEquals(parent, lineage.item(parent.id))
    }

    @Test fun snapshotsOwnTheirRecipesTagsAndMemberships() {
        val text = TextOverlay(content = "Retained text")
        val overlays = mutableListOf(text)
        val document = EditDocument(creative = CreativeDocument(text = overlays))
        val root = accepted(RegularCatalog.empty().importOriginal(asset(1), id(2), id(3), "Original", document))
        overlays.clear()
        val revision = requireNotNull(root.item(id(2)).let { it?.head })
        assertEquals(listOf(text), revision.document().creative.text)
        (revision.document().creative.text as MutableList<TextOverlay>).clear()
        assertEquals(listOf(text), revision.document().creative.text)

        val labels = linkedSetOf(" One ", "ONE", "Two")
        val scored = accepted(root.updateItem(id(2), 1, RegularCatalog.Metadata("Original", 5, tags = labels)))
        labels.clear()
        val itemTags = requireNotNull(scored.item(id(2))).metadata.tags
        assertEquals(setOf("one", "two"), itemTags)
        assertThrows(UnsupportedOperationException::class.java) { (itemTags as MutableSet<String>).clear() }

        val collection = accepted(scored.createCollection(id(4), "Set"))
        val linked = accepted(collection.setMembership(id(4), 1, id(2), true))
        val membership = requireNotNull(linked.collection(id(4))).itemIds
        assertEquals(setOf(id(2)), membership)
        assertThrows(UnsupportedOperationException::class.java) { (membership as MutableSet<UUID>).clear() }
        assertTrue(requireNotNull(collection.collection(id(4))).itemIds.isEmpty())
        assertSame(scored, accepted(scored.renameItem(id(2), 2, " Original ")))
    }

    @Test fun expectedVersionsAndRetiredRevisionIdsRejectStaleOrCrossItemWrites() {
        val initial = RegularCatalog.empty().withOriginal(asset(1), id(2), id(3))
        val first = accepted(initial.edit(id(2), 1, id(4), exposure(.25f)))
        val second = accepted(first.edit(id(2), 2, id(5), exposure(.5f)))
        rejected(RegularCatalog.Rejection.STALE, second.edit(id(2), 1, id(6), exposure(.75f)))
        rejected(RegularCatalog.Rejection.STALE, second.renameItem(id(2), 1, "Stale"))
        rejected(RegularCatalog.Rejection.ID_COLLISION, second.createCollection(id(4), "Reused revision"))
        assertEquals(id(5), second.item(id(2))?.head?.id)
        assertEquals(3L, second.item(id(2))?.version)
        val undone = accepted(second.undo(id(2), 3))
        assertEquals(id(4), undone.item(id(2))?.head?.id)
        assertEquals(listOf(id(5)), undone.item(id(2))?.redo?.map { it.id })
        val redone = accepted(undone.redo(id(2), 4))
        assertEquals(id(5), redone.item(id(2))?.head?.id)
        assertEquals(5L, redone.item(id(2))?.version)
        val branch = accepted(undone.edit(id(2), 4, id(6), exposure(-.25f)))
        assertTrue(requireNotNull(branch.item(id(2))).redo.isEmpty())
        assertEquals(listOf(id(5)), undone.item(id(2))?.redo?.map { it.id })
        rejected(RegularCatalog.Rejection.ID_COLLISION, branch.edit(id(2), 5, id(5), exposure(-.5f)))
        rejected(RegularCatalog.Rejection.EMPTY_HISTORY, branch.redo(id(2), 5))
        assertEquals(exposure(-.25f), branch.item(id(2))?.head?.document())
        assertEquals(initial.sourceAsset(id(1)), branch.sourceAsset(id(1)))
    }

    @Test fun ratingFlagTagsAndCollectionsComposeDeterministicallyAcrossARealHundredItemCatalog() {
        var catalog = RegularCatalog.empty()
        for (i in 0 until 100) {
            val key = 1000L + i * 3
            catalog = catalog.withOriginal(asset(key), id(key + 1), id(key + 2))
            catalog = accepted(catalog.updateItem(id(key + 1), 1, RegularCatalog.Metadata(
                "Photo " + i, rating = i % 6,
                flag = if (i % 2 == 0) RegularCatalog.Flag.PICKED else RegularCatalog.Flag.REJECTED,
                tags = if (i % 4 == 0) setOf("City", "Blue Hour") else setOf("Rural")
            )))
        }
        assertEquals(100, catalog.sourceCount)
        assertEquals(100, catalog.itemCount)
        val collection = id(2_000)
        catalog = accepted(catalog.createCollection(collection, "  Portfolio  "))
        for (i in 0 until 60) {
            catalog = accepted(catalog.setMembership(collection, i + 1L, id(1001 + i * 3L), true))
        }
        assertEquals(60, catalog.query(RegularCatalog.Query(collectionId = collection)).size)
        assertEquals("Portfolio", catalog.collection(collection)?.name)
        val selected = RegularCatalog.Query(collection, setOf(" CITY ", "blue hour"), 4, RegularCatalog.Flag.PICKED)
        val expectedItems = listOf(4, 16, 28, 40, 52).map { id(1001 + it * 3L) }
        assertEquals(expectedItems, catalog.query(selected).map { it.id })
        val filtering = selected.copy(minimumRating = 0)
        assertEquals((0 until 60 step 4).map { id(1001 + it * 3L) }, catalog.query(filtering).map { it.id })
        assertTrue(catalog.query(filtering.copy(collectionId = id(7_000))).isEmpty())
        assertTrue(catalog.query(filtering.copy(requiredTags = setOf("City", "Rural"))).isEmpty())
        assertEquals(expectedItems, catalog.query(selected.copy(searchText = "   ")).map { it.id })
        assertEquals(expectedItems, catalog.query(selected.copy(searchText = "  LuE Ho  ")).map { it.id })
        val named = selected.copy(searchText = "  pHoTO 16 ")
        val photo16 = id(1001 + 16 * 3L)
        assertEquals(listOf(photo16), catalog.query(named).map { it.id })
        val outsideCollection = selected.copy(searchText = "pHoTo 64")
        assertTrue(catalog.query(outsideCollection).isEmpty())
        assertEquals(listOf(id(1001 + 64 * 3L)), catalog.query(outsideCollection.copy(collectionId = null)).map { it.id })
        assertTrue(catalog.query(selected.copy(searchText = "catalog.fixture")).isEmpty())
        assertTrue(catalog.query(selected.copy(searchText = "Portfolio")).isEmpty())
        assertTrue(catalog.query(selected.copy(searchText = "x".repeat(RegularCatalog.MAX_NAME_CHARS + 1))).isEmpty())
        val marked = requireNotNull(catalog.item(photo16))
        val decorated = accepted(catalog.updateItem(marked.id, marked.version,
            marked.metadata.copy(favorite = true, colorLabel = RegularCatalog.ColorLabel.RED)))
        val restricted = named.copy(favoritesOnly = true, colorLabel = RegularCatalog.ColorLabel.RED)
        assertEquals(listOf(photo16), decorated.query(restricted).map { it.id })
        assertTrue(decorated.query(restricted.copy(colorLabel = RegularCatalog.ColorLabel.BLUE)).isEmpty())
        val after = accepted(catalog.renameCollection(collection, 61, "Festival portfolio"))
        rejected(RegularCatalog.Rejection.STALE, after.setMembership(collection, 61, id(1001), false))
        val removed = accepted(after.setMembership(collection, 62, id(1001), false))
        assertEquals("Festival portfolio", removed.collection(collection)?.name)
        assertEquals(59, removed.query(RegularCatalog.Query(collectionId = collection)).size)
        assertEquals(100, removed.itemCount)
        assertEquals(100, removed.sourceCount)
        assertEquals(60, after.query(RegularCatalog.Query(collectionId = collection)).size)
    }

    @Test fun historyAndMetadataCapsRejectWholeOperationsWithoutEvictingOlderWork() {
        var catalog = RegularCatalog.empty().withOriginal(asset(1), id(2), id(3))
        for (i in 1 until RegularCatalog.MAX_REVISIONS_PER_ITEM) {
            catalog = accepted(catalog.edit(id(2), i.toLong(), id(1000 + i.toLong()), exposure(i / 100f)))
        }
        val item = requireNotNull(catalog.item(id(2)))
        assertEquals(40, item.undo.size)
        rejected(RegularCatalog.Rejection.HISTORY_LIMIT,
            catalog.edit(id(2), item.version, id(9_000), exposure(.9f)))
        for (metadata in listOf(
            item.metadata.copy(name = " "),
            item.metadata.copy(name = "x".repeat(121)),
            item.metadata.copy(rating = 6),
            item.metadata.copy(tags = (0..RegularCatalog.MAX_TAGS_PER_ITEM).map { "Tag-" + it }.toSet()),
            item.metadata.copy(tags = setOf("control\u0000character"))
        )) {
            rejected(RegularCatalog.Rejection.INVALID_METADATA, catalog.updateItem(id(2), item.version, metadata))
        }
        assertEquals(item, catalog.item(id(2)))
        assertEquals(id(3), item.undo.first().id)
        assertEquals(1, catalog.sourceCount)
        assertEquals(1, catalog.itemCount)
        val undo = accepted(catalog.undo(id(2), item.version))
        // Capacity rejection reserved no ID, and a deliberate branch can use the available slot.
        val applied = accepted(undo.edit(id(2), item.version + 1, id(9_000), exposure(.9f)))
        assertEquals(id(9_000), applied.item(id(2))?.head?.id)
        assertEquals(40, applied.item(id(2))?.undo?.size)
        assertEquals(item, catalog.item(id(2)))
    }

    @Test fun restoredCopyLineageRequiresAnEarlierItemWithTheSameSourceAsset() {
        val original = RegularCatalog.empty().withOriginal(asset(1), id(2), id(3))
        val additional = accepted(original.importOriginal(asset(1), id(4), id(5), "Another original"))
        val separate = additional.withOriginal(asset(6), id(7), id(8))
        val copied = accepted(separate.virtualCopy(id(4), 1, id(9), id(10), "Copy"))
        val snapshot = copied.dehydrate()
        val copy = snapshot.items.last()
        assertEquals(RegularCatalog.ItemOrigin.Original, copied.item(id(4))?.origin)
        assertEquals(RegularCatalog.ItemOrigin.VirtualCopy(id(4)), copy.origin)
        for (parent in listOf(id(7), id(9), id(45))) {
            val invalid = copy.copy(origin = RegularCatalog.ItemOrigin.VirtualCopy(parent))
            assertThrows(IllegalArgumentException::class.java) {
                RegularCatalog.adopt(snapshot.copy(items = snapshot.items.dropLast(1) + invalid))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            RegularCatalog.adopt(snapshot.copy(items = listOf(copy) + snapshot.items.dropLast(1)))
        }
        assertEquals(copy, RegularCatalog.adopt(snapshot).item(id(9)))
    }

    private fun RegularCatalog.withOriginal(source: RegularCatalog.SourceAsset, item: UUID, revision: UUID): RegularCatalog =
        accepted(importOriginal(source, item, revision, "Original"))

    private fun accepted(update: RegularCatalog.Update): RegularCatalog = (update as RegularCatalog.Update.Accepted).catalog

    private fun rejected(expected: RegularCatalog.Rejection, update: RegularCatalog.Update) {
        assertEquals(RegularCatalog.Update.Rejected(expected), update)
    }

    private fun exposure(value: Float): EditDocument = EditDocument(grade = Grade(exposure = value))

    private fun id(value: Long): UUID = UUID(0, value)

    private fun asset(value: Long, uri: String = "content://catalog.fixture/photo/" + value): RegularCatalog.SourceAsset =
        RegularCatalog.SourceAsset(id(value), uri, value.toString(16).padStart(64, '0'), 20_000 + value)
}
