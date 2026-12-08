package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class RegularCatalogCodecTest {
    @Test fun emptyCatalogMatchesTheIndependentlySpecifiedVersionOneWire() {
        val expectedLegacy = Base64.getDecoder().decode("R1pSQwABAAAAAAAAAAAAAAAAAAAAAGrH+phqQCbntbi+8gM9zNsycY/PdRJNv7xjlrcTPWQu")
        val oldIdentity = RegularCatalogCodec.Identity("6ac7fa986a4026e7b5b8bef2033dccdb32718fcf75124dbfbc6396b7133d642e", 54L)
        val source = BorrowedInput(expectedLegacy)
        val result = RegularCatalogCodec.read(source, expected = oldIdentity)
        assertEquals(oldIdentity, result.identity)
        assertEquals(0, result.catalog.itemCount)
        assertEquals(0, result.catalog.sourceCount)
        assertEquals(expectedLegacy.size, source.position)
        assertFalse(source.closed)

        val expectedCurrent = Base64.getDecoder().decode("R1pSQwACAAAAAAAAAAAAAAAAAAAAAIbqouEYUWv6W6exOgqg1VOgiL6uSn+fyhNL5XMN9dA0")
        val output = BorrowedOutput()
        val identity = RegularCatalogCodec.write(result.catalog, output)
        assertEquals(RegularCatalogCodec.Identity("86eaa2e118516bfa5ba7b13a0aa0d553a088beae4a7f9fca134be5730df5d034", 54L), identity)
        assertArrayEquals(expectedCurrent, output.toByteArray())
        assertFalse(output.closed)
        assertFalse(output.flushed)
    }

    @Test fun foldersRoundTripAndRejectCyclesStaleEditsAndDestructiveRemoval() {
        val parent = id(400)
        val child = id(401)
        val asset = id(402)
        val item = id(403)
        var catalog = accept(RegularCatalog.empty().createFolder(parent, "Library"))
        catalog = accept(catalog.createFolder(child, "Trips", parent))
        catalog = accept(catalog.importOriginal(RegularCatalog.SourceAsset(
            asset, "content://fixture/photos/trip", "0".repeat(64), 12
        ), item, id(404), "Road trip"))
        catalog = accept(catalog.moveItemToFolder(item, 1, child))
        assertEquals(RegularCatalog.Update.Rejected(RegularCatalog.Rejection.FOLDER_CONFLICT),
            catalog.createFolder(id(405), "trips", parent))
        assertEquals(RegularCatalog.Update.Rejected(RegularCatalog.Rejection.FOLDER_CONFLICT),
            catalog.updateFolder(parent, 1, "Library", child))
        assertEquals(RegularCatalog.Update.Rejected(RegularCatalog.Rejection.FOLDER_NOT_EMPTY),
            catalog.deleteEmptyFolder(child, 1))
        assertEquals(RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE),
            catalog.moveItemToFolder(item, 1, null))

        val output = ByteArrayOutputStream()
        val identity = RegularCatalogCodec.write(catalog, output)
        assertEquals(21, ByteBuffer.wrap(output.toByteArray()).getShort(4).toInt())
        val reopened = RegularCatalogCodec.read(output.toByteArray().inputStream(), expected = identity).catalog
        assertEquals(catalog.dehydrate(), reopened.dehydrate())
        val restored = RegularCatalogBackup.merge(RegularCatalog.empty(), reopened, emptyMap())
        assertEquals(reopened.dehydrate(), restored.dehydrate())
        assertSame(restored, RegularCatalogBackup.merge(restored, reopened, emptyMap()))
        assertEquals(listOf(item), reopened.query(RegularCatalog.Query(folderId = child)).map { it.id })
        assertTrue(reopened.query(RegularCatalog.Query(folderId = parent)).isEmpty())

        val invalid = reopened.dehydrate().let { snapshot ->
            snapshot.copy(folders = snapshot.folders.map {
                if (it.id == parent) it.copy(parentId = child) else it
            })
        }
        assertThrows(IllegalArgumentException::class.java) { RegularCatalog.adopt(invalid) }
        val moved = accept(reopened.updateFolder(child, 1, "Road trips", null))
        val removed = accept(moved.deleteEmptyFolder(parent, 1))
        assertNull(removed.folder(parent))
        assertEquals("Road trips", removed.folder(child)?.name)
        assertEquals(reopened.item(item), removed.item(item))
        assertEquals(reopened.sourceAsset(asset), removed.sourceAsset(asset))
    }

    @Test fun immutableHundredItemCatalogRoundTripsOwnershipBothHistorySidesAndRetiredIds() {
        var model = RegularCatalog.empty()
        for (i in 99 downTo 0) {
            val asset = id(1_000 + i * 3L)
            model = accept(model.importOriginal(RegularCatalog.SourceAsset(
                asset, "content://fixture/photos/./" + i + "?keep=A%2FB",
                (i + 1).toString(16).padStart(64, '0'), 30_000L + i
            ), id(1_001 + i * 3L), id(1_002 + i * 3L), "Picture " + i))
        }
        val original = id(1_001)
        model = accept(model.updateItem(original, 1, RegularCatalog.Metadata("Édit", 5,
            RegularCatalog.Flag.PICKED, linkedSetOf("zeta", "city"))))
        model = accept(model.edit(original, 2, id(50), exposure(.25f)))
        model = accept(model.edit(original, 3, id(51), exposure(.5f)))
        model = accept(model.undo(original, 4))
        val copyId = id(60)
        model = accept(model.virtualCopy(original, 5, copyId, id(61), "Alias"))
        model = accept(model.edit(copyId, 1, id(62), exposure(-.25f)))
        model = accept(model.undo(copyId, 2))
        model = accept(model.edit(copyId, 3, id(63), exposure(-.5f)))
        val collection = id(70)
        model = accept(model.createCollection(collection, "Editorial"))
        model = accept(model.setMembership(collection, 1, copyId, true))
        model = accept(model.setMembership(collection, 2, original, true))

        val output = BorrowedOutput()
        val identity = RegularCatalogCodec.write(model, output)
        val data = output.toByteArray()
        assertEquals(data.size.toLong(), identity.byteLength)
        assertEquals(sha(data.copyOf(data.size - 32)).hex(), identity.payloadSha256)
        val input = BorrowedInput(data)
        val decoded = RegularCatalogCodec.read(input, expected = identity)
        val restored = decoded.catalog
        assertEquals(identity, decoded.identity)
        assertEquals(101, restored.itemCount)
        assertEquals(100, restored.sourceCount)
        assertEquals(model.query(), restored.query())
        assertEquals(model.collections(), restored.collections())
        assertEquals(model.sourceAsset(id(1_000)), restored.sourceAsset(id(1_000)))
        assertEquals("content://fixture/photos/./0?keep=A%2FB", restored.sourceAsset(id(1_000))?.uri)
        assertEquals(id(50), restored.item(original)?.head?.id)
        assertEquals(listOf(id(51)), restored.item(original)?.redo?.map { it.id })
        assertEquals(id(63), restored.item(copyId)?.head?.id)
        assertEquals(RegularCatalog.ItemOrigin.Original, restored.item(original)?.origin)
        assertEquals(RegularCatalog.ItemOrigin.VirtualCopy(original), restored.item(copyId)?.origin)
        assertEquals(restored.item(original)?.sourceAssetId, restored.item(copyId)?.sourceAssetId)
        val matching = RegularCatalog.Query(collection, setOf(" CITY "), 5, RegularCatalog.Flag.PICKED)
        assertEquals(listOf(original, copyId), restored.query(matching).map { it.id })
        assertEquals(RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE),
            restored.renameItem(original, 4, "Stale name"))
        assertEquals(RegularCatalog.Update.Rejected(RegularCatalog.Rejection.ID_COLLISION),
            restored.edit(copyId, 4, id(62), exposure(-.75f)))
        val next = accept(restored.redo(original, 5))
        assertEquals(id(51), next.item(original)?.head?.id)
        assertEquals(id(63), next.item(copyId)?.head?.id)
        val repeated = ByteArrayOutputStream()
        assertEquals(identity, RegularCatalogCodec.write(restored, repeated))
        assertArrayEquals(data, repeated.toByteArray())
        assertEquals(data.size, input.position)
        assertFalse(input.closed)
    }

    @Test fun handEncodedCatalogAcceptsExactProviderUrisAndRejectsAValidStaleIdentity() {
        val wire = handWire()
        val first = RegularCatalogCodec.read(wire.sealed().inputStream())
        val item = requireNotNull(first.catalog.item(id(20)))
        assertEquals("Fixture", item.metadata.name)
        assertEquals(setOf("blue", "city"), item.metadata.tags)
        assertEquals(id(30), item.head.id)
        assertEquals(EditDocument(), item.head.document())
        assertEquals("content://fixture/path/./photo%2Fraw?ref=A", first.catalog.sourceAsset(id(10))?.uri)
        val reencoding = ByteArrayOutputStream()
        assertEquals(first.identity, RegularCatalogCodec.write(first.catalog, reencoding))
        assertArrayEquals(wire.sealed(), reencoding.toByteArray())

        val alternate = handWire(name = "Changed")
        assertEquals(wire.sealed().size, alternate.sealed().size)
        assertThrows(RegularCatalogCodec.Stale::class.java) {
            RegularCatalogCodec.read(alternate.sealed().inputStream(), first.identity)
        }
    }

    @Test fun versionOneItemsRetainExactIdentityAndUnrecordedOriginThroughMigration() {
        val old = handWire(version = 1).sealed()
        val decoded = RegularCatalogCodec.read(old.inputStream())
        assertEquals(sha(old.copyOf(old.size - 32)).hex(), decoded.identity.payloadSha256)
        assertEquals(RegularCatalog.ItemOrigin.Unrecorded, decoded.catalog.item(id(20))?.origin)
        val output = ByteArrayOutputStream()
        val updated = RegularCatalogCodec.write(decoded.catalog, output)
        assertNotEquals(decoded.identity, updated)
        val reread = RegularCatalogCodec.read(output.toByteArray().inputStream(), updated)
        assertEquals(decoded.catalog.query(), reread.catalog.query())
        assertEquals(RegularCatalog.ItemOrigin.Unrecorded, reread.catalog.item(id(20))?.origin)
        assertEquals(RegularCatalog.ItemOrigin.Original,
            RegularCatalogCodec.read(handWire().sealed().inputStream()).catalog.item(id(20))?.origin)
        assertThrows(RegularCatalogCodec.Malformed::class.java) {
            RegularCatalogCodec.read(handWire(copyParent = 20).sealed().inputStream())
        }
    }

    @Test fun versionThreeSmartRuleMatchesAnIndependentWireAndKeepsManualOwnership() {
        val wire = handWire(version = 3, smart = true)
        val encoded = wire.sealed()
        val loaded = RegularCatalogCodec.read(encoded.inputStream())
        val catalog = loaded.catalog
        val collection = requireNotNull(catalog.collection(id(60)))
        assertEquals(RegularCatalog.SmartRule(4, RegularCatalog.Flag.PICKED, setOf("blue", "city")), collection.rule)
        assertTrue(collection.itemIds.isEmpty())
        val smart = RegularCatalog.Query(collectionId = id(60))
        val manual = RegularCatalog.Query(collectionId = id(40))
        assertEquals(listOf(id(20)), catalog.query(smart).map { it.id })
        assertEquals(listOf(id(20)), catalog.query(manual).map { it.id })
        assertTrue(catalog.query(smart.copy(requiredTags = setOf("forest"))).isEmpty())
        assertEquals(RegularCatalog.Update.Rejected(RegularCatalog.Rejection.WRONG_COLLECTION_KIND),
            catalog.setMembership(id(60), 1, id(20), present = true))
        val written = ByteArrayOutputStream()
        assertEquals(loaded.identity, RegularCatalogCodec.write(catalog, written))
        assertArrayEquals(encoded, written.toByteArray())

        val item = requireNotNull(catalog.item(id(20)))
        val changed = accept(catalog.updateItem(item.id, item.version, item.metadata.copy(rating = 3)))
        assertTrue(changed.query(smart).isEmpty())
        assertEquals(listOf(item.id), changed.query(manual).map { it.id })
        val weaker = requireNotNull(collection.rule).copy(minimumRating = 3)
        val revised = accept(changed.updateSmartCollection(collection.id, collection.version, collection.name, weaker))
        assertEquals(listOf(item.id), revised.query(smart).map { it.id })
        assertEquals(item.head, revised.item(item.id)?.head)
        assertEquals(RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE),
            revised.deleteSmartCollection(collection.id, collection.version))
        val deleted = accept(revised.deleteSmartCollection(collection.id, collection.version + 1))
        assertEquals(RegularCatalog.Update.Rejected(RegularCatalog.Rejection.ID_COLLISION),
            deleted.createSmartCollection(collection.id, collection.name, weaker))
        val ordinary = ByteArrayOutputStream()
        RegularCatalogCodec.write(deleted, ordinary)
        assertEquals(2, ByteBuffer.wrap(ordinary.toByteArray()).getShort(4).toInt())
        assertEquals(listOf(item.id), RegularCatalogCodec.read(ordinary.toByteArray().inputStream())
            .catalog.query(manual).map { it.id })
    }

    @Test fun checksummedSmartRulesRejectUnsupportedKindRatingFlagAndNoncanonicalTags() {
        val wire = handWire(version = 3, smart = true)
        val malformed = listOf<Pair<String, ByteBuffer.() -> Unit>>(
            "kind" to { put(wire.at("smartKind"), 2) },
            "rating" to { put(wire.at("smartRating"), 6) },
            "flag" to { put(wire.at("smartFlag"), 4) },
            "tag count" to { putInt(wire.at("smartTagCount"), RegularCatalog.MAX_TAGS_PER_ITEM + 1) },
            "tag lowercase" to { put(wire.at("smartTag"), 'B'.code.toByte()) },
            "allocation" to { putLong(wire.at("allocatedLast") + 8, 70L) }
        )
        for ((label, mutate) in malformed) assertThrows(label, RegularCatalogCodec.Malformed::class.java) {
            RegularCatalogCodec.read(wire.sealed(mutate).inputStream())
        }
        assertThrows(RegularCatalogCodec.Malformed::class.java) {
            RegularCatalogCodec.read(handWire(version = 3).sealed().inputStream())
        }
    }

    @Test fun descriptionVersionRoundTripsIndependentMultilineWireAndKeepsOldShapes() {
        val description = "  Café & 山\n\tMorning 🦊  "
        val wire = handWire(version = 7, favorite = true, itemColor = 4, description = description)
        val encoded = wire.sealed()
        val catalog = RegularCatalogCodec.read(encoded.inputStream()).catalog
        val item = requireNotNull(catalog.item(id(20)))
        assertEquals(RegularCatalog.Metadata("Fixture", 4, RegularCatalog.Flag.PICKED, setOf("blue", "city"),
            favorite = true, colorLabel = RegularCatalog.ColorLabel.BLUE, description = description), item.metadata)
        val output = ByteArrayOutputStream()
        RegularCatalogCodec.write(catalog, output)
        assertArrayEquals(encoded, output.toByteArray())

        val oldBytes = handWire(version = 6, favorite = true, itemColor = 4).sealed()
        val old = RegularCatalogCodec.read(oldBytes.inputStream()).catalog
        assertEquals("", old.item(item.id)?.metadata?.description)
        output.reset()
        RegularCatalogCodec.write(old, output)
        assertArrayEquals(oldBytes, output.toByteArray())

        val cleared = accept(catalog.updateItem(item.id, item.version, item.metadata.copy(description = "")))
        output.reset()
        RegularCatalogCodec.write(cleared, output)
        assertEquals(6, ByteBuffer.wrap(output.toByteArray()).getShort(4).toInt())
        assertEquals(cleared.dehydrate(), RegularCatalogCodec.read(output.toByteArray().inputStream()).catalog.dehydrate())

        val lineEndings = accept(old.updateItem(item.id, item.version,
            item.metadata.copy(description = "First\r\nSecond\rThird")))
        assertEquals("First\nSecond\nThird", lineEndings.item(item.id)?.metadata?.description)
        for (malformed in listOf("x".repeat(RegularCatalog.MAX_DESCRIPTION_CHARS + 1), "bad\u0000", "bad\uFFFF")) {
            assertEquals(RegularCatalog.Update.Rejected(RegularCatalog.Rejection.INVALID_METADATA),
                catalog.updateItem(item.id, item.version, item.metadata.copy(description = malformed)))
        }
        for (malformed in listOf(
            handWire(version = 7).sealed(),
            handWire(version = 7, description = "Invalid\rline ending").sealed(),
            wire.sealed { put(wire.at("descriptionPresence"), 2) },
            wire.sealed { putInt(wire.at("descriptionLength"), 0) }
        )) {
            assertThrows(RegularCatalogCodec.Malformed::class.java) { RegularCatalogCodec.read(malformed.inputStream()) }
        }
    }

    @Test fun copyrightNoticeVersionImportsIndependentWireAndDistinguishesAbsenceFromClear() {
        val legacyBytes = handWire(version = 7, description = "Existing description").sealed()
        val legacy = RegularCatalogCodec.read(legacyBytes.inputStream()).catalog
        val item = requireNotNull(legacy.item(id(20)))
        assertNull(item.metadata.copyrightNotice)
        val output = ByteArrayOutputStream()
        RegularCatalogCodec.write(legacy, output)
        assertArrayEquals(legacyBytes, output.toByteArray())

        val notice = "  © Café & 山\nPress  "
        for (expected in listOf(notice, "")) {
            val bytes = handWire(version = 13, description = item.metadata.description, copyrightNotice = expected).sealed()
            val current = RegularCatalogCodec.read(bytes.inputStream()).catalog
            assertEquals(item.metadata.copy(copyrightNotice = expected), current.item(item.id)?.metadata)
            output.reset()
            RegularCatalogCodec.write(current, output)
            assertArrayEquals(bytes, output.toByteArray())
        }
        val authored = accept(legacy.updateItem(item.id, item.version,
            item.metadata.copy(copyrightNotice = "© Author\r\nCafé")))
        assertEquals("© Author\nCafé", authored.item(item.id)?.metadata?.copyrightNotice)
        val canonical = handWire(version = 13, copyrightNotice = notice)
        for (invalid in listOf(
            handWire(version = 13).sealed(),
            handWire(version = 13, copyrightNotice = "Noncanonical\rnewline").sealed(),
            canonical.sealed { put(canonical.at("copyrightPresence"), 3) },
            canonical.sealed { putInt(canonical.at("copyrightLength"), 0) }
        )) {
            assertThrows(RegularCatalogCodec.Malformed::class.java) { RegularCatalogCodec.read(invalid.inputStream()) }
        }
    }

    @Test fun creatorVersionPreservesOrderedNamesAndDistinguishesOmissionFromExplicitClear() {
        val rights = "Legacy rights"
        val legacyBytes = handWire(version = 13, copyrightNotice = rights).sealed()
        val legacy = RegularCatalogCodec.read(legacyBytes.inputStream()).catalog
        val item = requireNotNull(legacy.item(id(20)))
        assertNull(item.metadata.creators)
        val output = ByteArrayOutputStream()
        RegularCatalogCodec.write(legacy, output)
        assertArrayEquals(legacyBytes, output.toByteArray())

        val names = listOf("東京 🦊", "Café & <Press>, Á")
        for (expected in listOf(names, emptyList())) {
            val bytes = handWire(version = 14, copyrightNotice = rights, creators = expected).sealed()
            val decoded = RegularCatalogCodec.read(bytes.inputStream()).catalog
            assertEquals(item.metadata.copy(creators = expected), decoded.item(item.id)?.metadata)
            output.reset()
            RegularCatalogCodec.write(decoded, output)
            assertArrayEquals(bytes, output.toByteArray())
        }
        val authored = accept(legacy.updateItem(item.id, item.version,
            item.metadata.copy(creators = listOf("  東京 🦊 ", "Café & <Press>, Á"))))
        assertEquals(names, authored.item(item.id)?.metadata?.creators)
        assertEquals(legacy.sourceAsset(item.sourceAssetId), authored.sourceAsset(item.sourceAssetId))
        assertEquals(item.head, authored.item(item.id)?.head)

        val canonical = handWire(version = 14, creators = names)
        for (malformed in listOf(
            handWire(version = 14).sealed(),
            handWire(version = 14, creators = listOf("Repetition", "Repetition")).sealed(),
            handWire(version = 14, creators = listOf(" Noncanonical ")).sealed(),
            handWire(version = 14, creators = listOf("A".repeat(121))).sealed(),
            canonical.sealed { put(canonical.at("creatorsPresence"), 3) },
            canonical.sealed { putInt(canonical.at("creatorCount"), 0) },
            canonical.sealed { putInt(canonical.at("creatorCount"), 17) }
        )) {
            assertThrows(RegularCatalogCodec.Malformed::class.java) { RegularCatalogCodec.read(malformed.inputStream()) }
        }
    }

    @Test fun independentlyEncodedFavoritesVersionPreservesExistingMetadataAndSavedFilter() {
        val wire = handWire(version = 5, smart = true, favorite = true, favoritesRule = true)
        val input = wire.sealed()
        val decoded = RegularCatalogCodec.read(input.inputStream()).catalog
        val item = requireNotNull(decoded.item(id(20)))
        assertEquals(RegularCatalog.Metadata("Fixture", 4, RegularCatalog.Flag.PICKED,
            setOf("blue", "city"), favorite = true), item.metadata)
        val saved = requireNotNull(decoded.collection(id(60)))
        assertTrue(requireNotNull(saved.rule).favoritesOnly)
        assertEquals(listOf(item), decoded.query(RegularCatalog.Query(collectionId = saved.id)))
        assertEquals(listOf(item), decoded.query(RegularCatalog.Query(favoritesOnly = true)))
        val output = ByteArrayOutputStream()
        RegularCatalogCodec.write(decoded, output)
        assertArrayEquals(input, output.toByteArray())
    }

    @Test fun favoritesArePerItemAndVirtualCopyOwnsItsInheritedState() {
        val decoded = RegularCatalogCodec.read(handWire(version = 2).sealed().inputStream()).catalog
        val original = requireNotNull(decoded.item(id(20)))
        fun accepted(result: RegularCatalog.Update) = (result as RegularCatalog.Update.Accepted).catalog
        val favored = accepted(decoded.updateItem(original.id, original.version, original.metadata.copy(favorite = true)))
        val first = requireNotNull(favored.item(original.id))
        val copyId = id(70)
        val withCopy = accepted(favored.virtualCopy(first.id, first.version, copyId, id(71), "Separate favorite"))
        val copy = requireNotNull(withCopy.item(copyId))
        assertTrue(copy.metadata.favorite)
        assertEquals(first.sourceAssetId, copy.sourceAssetId)
        assertNotEquals(first.head.id, copy.head.id)
        val after = accepted(withCopy.updateItem(copy.id, copy.version, copy.metadata.copy(favorite = false)))
        assertEquals(first, after.item(first.id))
        assertEquals(copy.metadata.copy(favorite = false), after.item(copyId)?.metadata)
        assertEquals(listOf(first), after.query(RegularCatalog.Query(favoritesOnly = true)))
        assertEquals(RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE),
            after.updateItem(copy.id, copy.version, copy.metadata))

        val stackId = id(72)
        val stacked = accepted(after.saveStack(stackId, null, "Both copies", listOf(first.id, copyId)))
        fun roundTrip(catalog: RegularCatalog): Pair<Int, RegularCatalog> {
            val output = ByteArrayOutputStream()
            RegularCatalogCodec.write(catalog, output)
            val bytes = output.toByteArray()
            return ByteBuffer.wrap(bytes).getShort(4).toInt() to RegularCatalogCodec.read(bytes.inputStream()).catalog
        }
        val (v5, reopened) = roundTrip(stacked)
        assertEquals(5, v5)
        assertEquals(stacked.dehydrate(), reopened.dehydrate())
        val clear = accepted(reopened.updateItem(first.id, first.version, first.metadata.copy(favorite = false)))
        val (v4, legacyShape) = roundTrip(clear)
        assertEquals(4, v4)
        assertEquals(clear.dehydrate(), legacyShape.dehydrate())
    }

    @Test fun favoritesWireRejectsNoncanonicalFlagsAndUnneededVersion() {
        val wire = handWire(version = 5, smart = true, favorite = true, favoritesRule = true)
        assertThrows(RegularCatalogCodec.Malformed::class.java) {
            RegularCatalogCodec.read(wire.sealed { put(wire.at("favorite"), 2) }.inputStream())
        }
        assertThrows(RegularCatalogCodec.Malformed::class.java) {
            RegularCatalogCodec.read(wire.sealed { put(wire.at("smartFavorite"), 2) }.inputStream())
        }
        assertThrows(RegularCatalogCodec.Malformed::class.java) {
            RegularCatalogCodec.read(handWire(version = 5, smart = true).sealed().inputStream())
        }
    }

    @Test fun colorWirePreservesIndependentItemRatingFavoriteAndSavedRule() {
        val fixture = handWire(version = 6, smart = true, favorite = true, favoritesRule = true,
            itemColor = 4, ruleColor = 4)
        val bytes = fixture.sealed()
        val catalog = RegularCatalogCodec.read(bytes.inputStream()).catalog
        val blue = RegularCatalog.ColorLabel.BLUE
        val original = requireNotNull(catalog.item(id(20)))
        val smart = requireNotNull(catalog.collection(id(60)))
        assertEquals(RegularCatalog.Metadata("Fixture", 4, RegularCatalog.Flag.PICKED,
            setOf("blue", "city"), favorite = true, colorLabel = blue), original.metadata)
        assertEquals(RegularCatalog.SmartRule(4, RegularCatalog.Flag.PICKED, setOf("blue", "city"),
            favoritesOnly = true, colorLabel = blue), smart.rule)
        assertEquals(listOf(original), catalog.query(RegularCatalog.Query(collectionId = smart.id)))
        assertEquals(emptyList<RegularCatalog.Item>(), catalog.query(RegularCatalog.Query(
            collectionId = smart.id, colorLabel = RegularCatalog.ColorLabel.RED)))
        assertArrayEquals(bytes, ByteArrayOutputStream().also { RegularCatalogCodec.write(catalog, it) }.toByteArray())

        val withCopy = accept(catalog.virtualCopy(original.id, original.version, id(70), id(71), "Pier copy"))
        val copy = requireNotNull(withCopy.item(id(70)))
        assertEquals(blue, copy.metadata.colorLabel)
        assertEquals(original.sourceAssetId, copy.sourceAssetId)
        assertNotEquals(original.head.id, copy.head.id)
        val changed = accept(withCopy.updateItem(copy.id, copy.version,
            copy.metadata.copy(colorLabel = RegularCatalog.ColorLabel.RED)))
        assertEquals(original, changed.item(original.id))
        assertEquals(listOf(original), changed.query(RegularCatalog.Query(collectionId = smart.id)))
        assertEquals(RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE),
            changed.updateItem(copy.id, copy.version, copy.metadata))
    }

    @Test fun colorWireRejectsUnknownCodesAndRedundantNewVersion() {
        val fixture = handWire(version = 6, smart = true, itemColor = 1, ruleColor = 5)
        assertThrows(RegularCatalogCodec.Malformed::class.java) {
            RegularCatalogCodec.read(fixture.sealed { put(fixture.at("itemColor"), 6) }.inputStream())
        }
        assertThrows(RegularCatalogCodec.Malformed::class.java) {
            RegularCatalogCodec.read(fixture.sealed { put(fixture.at("ruleColor"), 255.toByte()) }.inputStream())
        }
        assertThrows(RegularCatalogCodec.Malformed::class.java) {
            RegularCatalogCodec.read(handWire(version = 6, favorite = true).sealed().inputStream())
        }
    }

    @Test fun hashAndExactEofRejectCorruptionTruncationAndExtraBodies() {
        val wire = handWire()
        val good = wire.sealed()
        val wrongBody = good.copyOf().apply { this[wire.at("itemNameData")] = 'A'.code.toByte() }
        val wrongFooter = good.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        val failed = listOf(
            wrongBody, wrongFooter, good.copyOf(5), good.copyOf(wire.at("itemNameData") + 2),
            good.copyOf(good.size - 1), good + byteArrayOf(0), good + good
        )
        for (bytes in failed) assertThrows(RegularCatalogCodec.Malformed::class.java) {
            RegularCatalogCodec.read(bytes.inputStream())
        }
    }

    @Test fun rechecksChecksummedRecordsForBoundsCanonicalWireAndOwnership() {
        val wire = handWire()
        val mutations = listOf<Pair<String, ByteBuffer.() -> Unit>>(
            "version" to { putShort(4, 4) },
            "unknown item origin" to { put(wire.at("origin"), 5) },
            "source count" to { putInt(6, RegularCatalog.MAX_SOURCES + 1) },
            "source unknown allocation" to { putLong(wire.at("allocatedFirst") + 8, 5L) },
            "source URI length before allocation" to { putInt(wire.at("uriLength"), Int.MAX_VALUE) },
            "source URI scheme canonical" to { put(wire.at("uriData"), 'C'.code.toByte()) },
            "unknown item source" to { putLong(wire.at("itemSource") + 8, 99L) },
            "source reused as an item id" to { putLong(wire.at("itemId") + 8, 10L) },
            "item version" to { putLong(wire.at("itemVersion"), 0L) },
            "non-UTF8 label" to { put(wire.at("itemNameData"), 0x80.toByte()) },
            "out of range rating" to { put(wire.at("rating"), 6) },
            "unknown flag" to { put(wire.at("flag"), 3) },
            "noncanonical tags" to { "blue".toByteArray().forEachIndexed { i, n -> put(wire.at("secondTag") + i, n) } },
            "history count" to { putInt(wire.at("history"), RegularCatalog.MAX_REVISIONS_PER_ITEM) },
            "revision reused as item id" to { putLong(wire.at("revisionId") + 8, 20L) },
            "recipe length before allocation" to { putInt(wire.at("recipeLength"), RegularCatalog.MAX_RECIPE_CHARS + 1) },
            "non-ASCII recipe" to { put(wire.at("recipeData"), 0x80.toByte()) },
            "unknown collection member" to { putLong(wire.at("memberId") + 8, 99L) },
            "stale collection version" to { putLong(wire.at("collectionVersion"), 1L) },
            "duplicate allocated IDs" to { putLong(wire.at("allocatedFirst") + 24, 10L) }
        )
        for ((name, edit) in mutations) {
            val bytes = wire.sealed(edit)
            assertThrows(name, RegularCatalogCodec.Malformed::class.java) { RegularCatalogCodec.read(bytes.inputStream()) }
        }
        val recipe = EditDocumentCodec.encode(EditDocument()) + "\n"
        assertThrows(RegularCatalogCodec.Malformed::class.java) {
            RegularCatalogCodec.read(handWire(recipe = recipe).sealed().inputStream())
        }
    }

    @Test fun cancellationAndOversizedDeclarationsLeaveBorrowedStreamsAndOldStateIntact() {
        val wire = handWire()
        val original = RegularCatalogCodec.read(wire.sealed().inputStream()).catalog
        val output = BorrowedOutput().apply { write(77) }
        val cancel = CancellationException("Cancelled catalog operation")
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            RegularCatalogCodec.write(original, output) { throw cancel }
        })
        assertArrayEquals(byteArrayOf(77), output.toByteArray())
        assertFalse(output.closed)
        val source = BorrowedInput(wire.sealed())
        var checks = 0
        assertSame(cancel, assertThrows(CancellationException::class.java) {
            RegularCatalogCodec.read(source) { if (++checks == 4) throw cancel }
        })
        assertFalse(source.closed)

        val oversized = wire.sealed { putInt(wire.at("recipeLength"), Int.MAX_VALUE) }
        val limited = BorrowedInput(oversized)
        assertThrows(RegularCatalogCodec.Malformed::class.java) { RegularCatalogCodec.read(limited) }
        assertEquals(RegularCatalog.Update.Rejected(RegularCatalog.Rejection.INVALID_METADATA),
            original.renameItem(id(20), 1, "Broken \uD800"))
        assertEquals("Fixture", original.item(id(20))?.metadata?.name)
        assertEquals(id(30), original.item(id(20))?.head?.id)
    }

    private data class HandWire(val payload: ByteArray, val positions: Map<String, Int>) {
        fun at(name: String): Int = positions.getValue(name)

        fun sealed(edit: ByteBuffer.() -> Unit = {}): ByteArray {
            val bytes = payload.copyOf().also { ByteBuffer.wrap(it).apply(edit) }
            return bytes + MessageDigest.getInstance("SHA-256").digest(bytes)
        }
    }

    /** Independent minimal nonempty fixture, without using the production catalog encoder. */
    private fun handWire(
        name: String = "Fixture", recipe: String = EditDocumentCodec.encode(EditDocument()),
        version: Int = 2, copyParent: Long? = null, smart: Boolean = false,
        favorite: Boolean = false, favoritesRule: Boolean = false,
        itemColor: Int = 0, ruleColor: Int = 0, description: String = "", copyrightNotice: String? = null,
        creators: List<String>? = null
    ): HandWire {
        val buffer = ByteArrayOutputStream()
        val data = DataOutputStream(buffer)
        val positions = mutableMapOf<String, Int>()
        fun mark(label: String) { positions[label] = buffer.size() }
        fun uuid(value: Long) {
            data.writeLong(0)
            data.writeLong(value)
        }
        fun string(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            data.writeInt(bytes.size)
            data.write(bytes)
        }

        data.write(byteArrayOf(0x47, 0x5a, 0x52, 0x43))
        data.writeShort(version)
        data.writeInt(1)
        uuid(10)
        mark("uriLength")
        val uri = "content://fixture/path/./photo%2Fraw?ref=A".toByteArray(Charsets.US_ASCII)
        data.writeInt(uri.size)
        mark("uriData")
        data.write(uri)
        data.writeLong(789)
        data.write(ByteArray(32) { 0xbb.toByte() })
        if (version >= 9) data.writeByte(0) // ordinary source

        data.writeInt(1)
        mark("itemId")
        uuid(20)
        mark("itemSource")
        uuid(10)
        mark("itemVersion")
        data.writeLong(1)
        mark("origin")
        if (version >= 2) {
            data.writeByte(if (copyParent == null) 0 else 1)
            if (copyParent != null) uuid(copyParent)
        }
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        data.writeInt(nameBytes.size)
        mark("itemNameData")
        data.write(nameBytes)
        mark("rating")
        data.writeByte(4)
        mark("flag")
        data.writeByte(1)
        if (version >= 5) {
            mark("favorite")
            data.writeByte(if (favorite) 1 else 0)
        }
        if (version >= 6) {
            mark("itemColor")
            data.writeByte(itemColor)
        }
        if (version >= 7) {
            mark("descriptionPresence")
            data.writeByte(if (description.isEmpty()) 0 else 1)
            if (description.isNotEmpty()) {
                mark("descriptionLength")
                string(description)
            }
        }
        if (version >= 8) data.writeByte(0) // no credit
        if (version >= 13) {
            mark("copyrightPresence")
            when {
                copyrightNotice == null -> data.writeByte(0)
                copyrightNotice.isEmpty() -> data.writeByte(2)
                else -> {
                    data.writeByte(1)
                    mark("copyrightLength")
                    string(copyrightNotice)
                }
            }
        }
        if (version >= 14) {
            mark("creatorsPresence")
            when {
                creators == null -> data.writeByte(0)
                creators.isEmpty() -> data.writeByte(2)
                else -> {
                    data.writeByte(1)
                    mark("creatorCount")
                    data.writeInt(creators.size)
                    creators.forEach(::string)
                }
            }
        }
        data.writeInt(2)
        string("blue")
        data.writeInt(4)
        mark("secondTag")
        data.write("city".toByteArray(Charsets.US_ASCII))
        mark("history")
        data.writeInt(0)
        data.writeInt(0)
        mark("revisionId")
        uuid(30)
        mark("recipeLength")
        data.writeInt(recipe.length)
        mark("recipeData")
        data.write(recipe.toByteArray(Charsets.US_ASCII))

        data.writeInt(if (smart) 2 else 1)
        uuid(40)
        mark("collectionVersion")
        data.writeLong(2)
        string("Collection")
        if (version >= 3) data.writeByte(0)
        data.writeInt(1)
        mark("memberId")
        uuid(20)
        if (smart) {
            uuid(60)
            data.writeLong(1)
            string("Blue cities")
            mark("smartKind")
            data.writeByte(1)
            mark("smartRating")
            data.writeByte(4)
            mark("smartFlag")
            data.writeByte(2)
            if (version >= 5) {
                mark("smartFavorite")
                data.writeByte(if (favoritesRule) 1 else 0)
            }
            if (version >= 6) {
                mark("ruleColor")
                data.writeByte(ruleColor)
            }
            mark("smartTagCount")
            data.writeInt(2)
            data.writeInt(4)
            mark("smartTag")
            data.write("blue".toByteArray(Charsets.US_ASCII))
            string("city")
            if (version >= 12) data.writeByte(0) // no saved search text
        }

        if (version >= 5) data.writeInt(0) // no stacks
        data.writeInt(if (smart) 6 else 5)
        mark("allocatedFirst")
        for (number in listOf(10L, 20L, 30L, 40L, 50L)) uuid(number)
        if (smart) {
            mark("allocatedLast")
            uuid(60)
        }
        return HandWire(buffer.toByteArray(), positions)
    }

    private class BorrowedOutput : ByteArrayOutputStream() {
        var closed = false
        var flushed = false
        override fun close() { closed = true }
        override fun flush() { flushed = true }
    }

    private class BorrowedInput(private val data: ByteArray) : InputStream() {
        var position = 0
            private set
        var closed = false
            private set

        override fun read(): Int = if (position == data.size) -1 else data[position++].toInt() and 255

        override fun read(destination: ByteArray, offset: Int, length: Int): Int {
            if (position == data.size) return -1
            val count = minOf(length, data.size - position, 37)
            data.copyInto(destination, offset, position, position + count)
            position += count
            return count
        }

        override fun close() { closed = true }
    }

    private fun accept(result: RegularCatalog.Update): RegularCatalog = (result as RegularCatalog.Update.Accepted).catalog

    private fun id(value: Long): UUID = UUID(0, value)

    private fun exposure(value: Float) = EditDocument(grade = Grade(exposure = value))

    private fun sha(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }
}
