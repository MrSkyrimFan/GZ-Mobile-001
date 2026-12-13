package com.greenezone.gzphotoeditor.editor

import java.net.URI
import java.net.URISyntaxException
import java.text.Normalizer
import java.util.Collections
import java.util.Locale
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/** An immutable Regular catalog snapshot. Each operation either returns a complete update or rejects it. */
internal class RegularCatalog private constructor(private val state: State) {
    data class Png16Srgb(val width: Int, val height: Int) {
        init { require(PrecisionPng16.supportsStandardDimensions(width, height)) }
    }

    data class Png16DisplayP3(val width: Int, val height: Int) {
        init { require(PrecisionPng16.supportsStandardDimensions(width, height)) }
    }

    data class BayerDng(val width: Int, val height: Int) {
        init { require(PrecisionPng16.supportsStandardDimensions(width, height)) }
    }

    data class LinearDng(val width: Int, val height: Int) {
        init { require(PrecisionPng16.supportsStandardDimensions(width, height)) }
    }

    data class Tiff16(val width: Int, val height: Int, val profile: RegularWorkingProfile) {
        init { require(PrecisionPng16.supportsStandardDimensions(width, height)) }
    }

    data class SourceAsset(
        val id: UUID, val uri: String, val sha256: String, val byteLength: Long, val png16Srgb: Png16Srgb? = null,
        val bayerDng: BayerDng? = null,
        val png16DisplayP3: Png16DisplayP3? = null,
        val tiff16: Tiff16? = null,
        val linearDng: LinearDng? = null,
        val rawCamera: RegularRawCameraCapability? = null
    ) {
        init {
            require(listOfNotNull(png16Srgb, bayerDng, png16DisplayP3, tiff16, linearDng, rawCamera).size <= 1) {
                "A catalog source has one native type."
            }
            if (rawCamera != null) {
                val identity = RegularPrecisionSource.Identity(sha256, byteLength, rawCamera.width, rawCamera.height)
                require(rawCamera.acceptsIdentity(identity)) { "The Catalog camera RAW identity is invalid." }
            }
        }

        val precisionFormat: RegularPrecisionFormat? get() = when {
            png16Srgb != null || png16DisplayP3 != null -> RegularPrecisionFormat.PNG16
            bayerDng != null || linearDng != null -> RegularPrecisionFormat.DNG
            tiff16 != null -> RegularPrecisionFormat.TIFF16
            else -> rawCamera?.format
        }

        val isRaw: Boolean get() = bayerDng != null || linearDng != null || rawCamera != null

        val png16Profile: PrecisionTiff16.ColorSpace? get() = when {
            png16Srgb != null -> PrecisionTiff16.ColorSpace.SRGB
            png16DisplayP3 != null -> PrecisionTiff16.ColorSpace.DISPLAY_P3
            else -> null
        }

        internal val managedProfile: PrecisionTiff16.ColorSpace? get() = tiff16?.profile?.space ?: png16Profile

        fun precisionIdentity(): RegularPrecisionSource.Identity? = when {
            png16Srgb != null -> RegularPrecisionSource.Identity(sha256, byteLength, png16Srgb.width, png16Srgb.height)
            bayerDng != null -> RegularPrecisionSource.Identity(sha256, byteLength, bayerDng.width, bayerDng.height)
            linearDng != null -> RegularPrecisionSource.Identity(sha256, byteLength, linearDng.width, linearDng.height)
            png16DisplayP3 != null -> RegularPrecisionSource.Identity(sha256, byteLength,
                png16DisplayP3.width, png16DisplayP3.height)
            tiff16 != null -> RegularPrecisionSource.Identity(sha256, byteLength, tiff16.width, tiff16.height)
            else -> rawCamera?.let { RegularPrecisionSource.Identity(sha256, byteLength, it.width, it.height) }
        }

        internal fun openPrecision(input: InputStream, checkActive: () -> Unit): RegularDevelopSource {
            val identity = requireNotNull(precisionIdentity())
            val source = when (precisionFormat) {
                RegularPrecisionFormat.PNG16 -> RegularPrecisionSource.openCatalog(input, identity, checkActive)
                RegularPrecisionFormat.TIFF16 -> RegularTiffSource.open(input, identity, checkActive)
                RegularPrecisionFormat.DNG ->
                    RegularDngSource.open(input, identity, checkActive).also(::verifyDngLayout)
                else -> RegularRawCameraSource.open(input, checkNotNull(rawCamera), identity, checkActive)
            }
            if (source.inputWorkingProfile()?.space != managedProfile) {
                throw IOException("The Catalog ${precisionFormat?.name} profile does not match the verified source.")
            }
            return source
        }

        internal fun verifyDngLayout(source: RegularDngSource) {
            val linear = source.metadata.bayer == null
            if (precisionFormat != RegularPrecisionFormat.DNG || linear != (linearDng != null)) {
                throw IOException("The Catalog DNG layout does not match the verified original.")
            }
        }
    }

    enum class Flag { UNFLAGGED, PICKED, REJECTED }

    enum class ColorLabel(val code: Int, val label: String) {
        RED(1, "Red"), YELLOW(2, "Yellow"), GREEN(3, "Green"), BLUE(4, "Blue"), PURPLE(5, "Purple")
    }

    data class Metadata(
        val name: String,
        val rating: Int = 0,
        val flag: Flag = Flag.UNFLAGGED,
        val tags: Set<String> = emptySet(),
        val favorite: Boolean = false,
        val colorLabel: ColorLabel? = null,
        val description: String = "",
        val creditLine: String? = null,
        val copyrightNotice: String? = null,
        val creators: List<String>? = null,
        val headline: String? = null
    )

    data class Revision internal constructor(val id: UUID, val recipe: String) {
        fun document(): EditDocument = checkNotNull(EditDocumentCodec.decode(recipe))
    }

    sealed interface ItemOrigin {
        data object Original : ItemOrigin
        data class VirtualCopy(val sourceItemId: UUID) : ItemOrigin
        /** Version 1 stored no provenance. Shared asset IDs alone cannot establish a copy. */
        data object Unrecorded : ItemOrigin
    }

    data class Item internal constructor(
        val id: UUID,
        val sourceAssetId: UUID,
        val version: Long,
        val metadata: Metadata,
        val head: Revision,
        val undo: List<Revision> = emptyList(),
        val redo: List<Revision> = emptyList(),
        val origin: ItemOrigin = ItemOrigin.Original,
        val folderId: UUID? = null
    )

    data class SmartRule(
        val minimumRating: Int = 0,
        val flag: Flag? = null,
        val requiredTags: Set<String> = emptySet(),
        val favoritesOnly: Boolean = false,
        val colorLabel: ColorLabel? = null,
        val searchText: String = "",
        val matchAnyTag: Boolean = false,
        val searchMetadata: Boolean = false
    ) {
        internal fun matches(metadata: Metadata, search: String = searchText.canonicalSearchText()): Boolean {
            val tagsMatch = if (matchAnyTag) requiredTags.any { it in metadata.tags }
                else metadata.tags.containsAll(requiredTags)
            return metadata.rating >= minimumRating && (flag == null || metadata.flag == flag) && tagsMatch &&
                (!favoritesOnly || metadata.favorite) && (colorLabel == null || colorLabel == metadata.colorLabel) &&
                metadata.matchesSearch(search, searchMetadata)
        }
    }

    data class Collection internal constructor(
        val id: UUID,
        val version: Long,
        val name: String,
        val itemIds: Set<UUID> = emptySet(),
        val rule: SmartRule? = null
    )

    data class Stack internal constructor(
        val id: UUID, val version: Long, val name: String, val memberIds: List<UUID>
    )

    /** A local Catalog location. An item can also belong to multiple independent collections. */
    data class Folder internal constructor(
        val id: UUID, val version: Long, val name: String, val parentId: UUID? = null
    )

    internal data class Snapshot(
        val sources: List<SourceAsset>,
        val items: List<Item>,
        val collections: List<Collection>,
        val allocatedIds: Set<UUID>,
        val stacks: List<Stack> = emptyList(),
        val folders: List<Folder> = emptyList()
    )

    internal fun dehydrate(): Snapshot = Snapshot(
        state.sources.values.toList(), state.items.values.toList(),
        state.collections.values.toList(), freeze(state.usedIds), state.stacks.values.toList(),
        state.folders.values.toList()
    )

    data class Query(
        val collectionId: UUID? = null,
        val requiredTags: Set<String> = emptySet(),
        val minimumRating: Int = 0,
        val flag: Flag? = null,
        val favoritesOnly: Boolean = false,
        val colorLabel: ColorLabel? = null,
        val searchText: String = "",
        val matchAnyTag: Boolean = false,
        val searchMetadata: Boolean = false,
        val folderId: UUID? = null
    )

    enum class SortOrder(val label: String) {
        ADDED("Added order"), TITLE("Title A–Z"), RATING("Highest rating")
    }

    enum class Rejection {
        INVALID_ID, ID_COLLISION, INVALID_SOURCE, SOURCE_CONFLICT, MISSING, STALE,
        INVALID_METADATA, INVALID_RECIPE, EMPTY_HISTORY, HISTORY_LIMIT, LIMIT, WRONG_COLLECTION_KIND, STACK_MEMBERSHIP,
        FOLDER_CONFLICT, FOLDER_NOT_EMPTY
    }

    sealed interface Update {
        data class Accepted(val catalog: RegularCatalog) : Update
        data class Rejected(val reason: Rejection) : Update
    }

    val sourceCount: Int get() = state.sources.size
    val itemCount: Int get() = state.items.size
    val collectionCount: Int get() = state.collections.size

    fun sourceAsset(id: UUID): SourceAsset? = state.sources[id]

    fun item(id: UUID): Item? = state.items[id]

    fun collection(id: UUID): Collection? = state.collections[id]

    fun collections(): List<Collection> = state.collections.values.toList()

    fun stacks(): List<Stack> = state.stacks.values.toList()

    fun stack(id: UUID): Stack? = state.stacks[id]

    fun folder(id: UUID): Folder? = state.folders[id]

    fun folders(): List<Folder> = state.folders.values.toList()

    /** Matches the requested metadata and text. Equal sort values retain catalog insertion order. */
    fun query(filter: Query = Query(), sort: SortOrder = SortOrder.ADDED): List<Item> {
        val currentFilter = normalizedRule(
            SmartRule(filter.minimumRating, filter.flag, filter.requiredTags, filter.favoritesOnly, filter.colorLabel,
                matchAnyTag = filter.matchAnyTag)
        ) ?: return emptyList()
        val selected = filter.collectionId?.let { state.collections[it] ?: return emptyList() }
        if (filter.folderId != null && filter.folderId !in state.folders) return emptyList()
        if (filter.searchText.length > MAX_NAME_CHARS || filter.searchText.any(Char::isISOControl)) return emptyList()
        val search = filter.searchText.trim().canonicalSearchText()
        val smartRule = selected?.rule
        val smartSearch = smartRule?.searchText?.canonicalSearchText().orEmpty()
        val matches = state.items.values.filter { item ->
            if (filter.folderId != null && item.folderId != filter.folderId) return@filter false
            val metadata = item.metadata
            if (!currentFilter.matches(metadata)) return@filter false
            if (!metadata.matchesSearch(search, filter.searchMetadata)) return@filter false
            smartRule?.matches(metadata, smartSearch) ?: (selected == null || item.id in selected.itemIds)
        }
        return when (sort) {
            SortOrder.ADDED -> matches
            SortOrder.TITLE -> matches.sortedBy { it.metadata.name.lowercase(Locale.ROOT) }
            SortOrder.RATING -> matches.sortedByDescending { it.metadata.rating }
        }
    }

    /** A registered source ID can be shared again only with its exact URI, size and digest. */
    fun importOriginal(
        asset: SourceAsset,
        itemId: UUID,
        revisionId: UUID,
        name: String,
        document: EditDocument = EditDocument(),
        folderId: UUID? = null
    ): Update {
        if (state.items.size >= MAX_ITEMS) return reject(Rejection.LIMIT)
        if (folderId != null && folderId !in state.folders) return reject(Rejection.MISSING)
        val uri = normalizeUri(asset.uri) ?: return reject(Rejection.INVALID_SOURCE)
        if (asset.byteLength <= 0 || !sha256Pattern.matches(asset.sha256) ||
            (asset.managedProfile != null && asset.byteLength > PrecisionPng16.MAX_SOURCE_BYTES) ||
            (asset.precisionFormat == RegularPrecisionFormat.DNG && asset.byteLength > DngSensor.MAX_SOURCE_BYTES)) {
            return reject(Rejection.INVALID_SOURCE)
        }
        val source = asset.copy(uri = uri)
        val current = state.sources[source.id]
        if (current != null && current != source) return reject(Rejection.SOURCE_CONFLICT)
        if (current == null && state.sources.size >= MAX_SOURCES) return reject(Rejection.LIMIT)
        val ids = if (current == null) listOf(source.id, itemId, revisionId) else listOf(itemId, revisionId)
        idFailure(ids)?.let { return reject(it) }
        val metadata = normalizedMetadata(Metadata(name)) ?: return reject(Rejection.INVALID_METADATA)
        return withRecipe(document) { recipe ->
            val item = Item(itemId, source.id, 1, metadata, Revision(revisionId, recipe), folderId = folderId)
            val sources = if (current == null) state.sources + (source.id to source) else state.sources
            addItem(item, ids, sources)
        }
    }

    fun virtualCopy(
        sourceItemId: UUID,
        expectedVersion: Long,
        newItemId: UUID,
        newRevisionId: UUID,
        name: String,
        document: EditDocument? = null
    ): Update {
        val item = item(sourceItemId) ?: return reject(Rejection.MISSING)
        if (item.version != expectedVersion) return reject(Rejection.STALE)
        if (state.items.size >= MAX_ITEMS) return reject(Rejection.LIMIT)
        val ids = listOf(newItemId, newRevisionId)
        idFailure(ids)?.let { return reject(it) }
        val metadata = normalizedMetadata(item.metadata.copy(name = name)) ?: return reject(Rejection.INVALID_METADATA)
        fun addCopy(recipe: String): Update {
            val copy = Item(newItemId, item.sourceAssetId, 1, metadata, Revision(newRevisionId, recipe),
                origin = ItemOrigin.VirtualCopy(item.id), folderId = item.folderId)
            return addItem(copy, ids, state.sources)
        }
        return if (document == null) addCopy(item.head.recipe) else withRecipe(document, ::addCopy)
    }

    fun updateItem(itemId: UUID, expectedVersion: Long, metadata: Metadata): Update {
        val item = item(itemId) ?: return reject(Rejection.MISSING)
        if (item.version != expectedVersion) return reject(Rejection.STALE)
        val normalized = normalizedMetadata(metadata) ?: return reject(Rejection.INVALID_METADATA)
        if (normalized == item.metadata) return acceptSame()
        return replaceItem(item.copy(metadata = normalized))
    }

    fun rateItems(itemVersions: Map<UUID, Long>, rating: Int): Update {
        if (rating !in 0..5) return reject(Rejection.INVALID_METADATA)
        return updateCullingMetadata(itemVersions) { it.copy(rating = rating) }
    }

    fun flagItems(itemVersions: Map<UUID, Long>, flag: Flag): Update =
        updateCullingMetadata(itemVersions) { it.copy(flag = flag) }

    fun labelItems(itemVersions: Map<UUID, Long>, colorLabel: ColorLabel?): Update =
        updateCullingMetadata(itemVersions) { it.copy(colorLabel = colorLabel) }

    private fun updateCullingMetadata(itemVersions: Map<UUID, Long>, change: (Metadata) -> Metadata): Update {
        val changed = itemVersions.mapNotNull { (id, expectedVersion) ->
            val current = item(id) ?: return reject(Rejection.MISSING)
            if (current.version != expectedVersion) return reject(Rejection.STALE)
            val metadata = change(current.metadata)
            if (metadata == current.metadata) null else current.copy(metadata = metadata)
        }
        if (changed.isEmpty()) return acceptSame()
        if (changed.any { it.version == Long.MAX_VALUE }) return reject(Rejection.LIMIT)
        val updated = changed.associate { item -> item.id to item.copy(version = item.version + 1) }
        return accepted(state.copy(items = state.items + updated))
    }

    fun renameItem(itemId: UUID, expectedVersion: Long, name: String): Update {
        val item = item(itemId) ?: return reject(Rejection.MISSING)
        return updateItem(itemId, expectedVersion, item.metadata.copy(name = name))
    }

    fun edit(itemId: UUID, expectedVersion: Long, revisionId: UUID, document: EditDocument): Update {
        val item = item(itemId) ?: return reject(Rejection.MISSING)
        if (item.version != expectedVersion) return reject(Rejection.STALE)
        val ids = listOf(revisionId)
        idFailure(ids)?.let { return reject(it) }
        return withRecipe(document) { recipe ->
            if (recipe == item.head.recipe) return@withRecipe acceptSame()
            if (item.undo.size + 2 > MAX_REVISIONS_PER_ITEM) return@withRecipe reject(Rejection.HISTORY_LIMIT)
            val retained = state.recipeBytes + recipe.length - item.redo.sumOf { it.recipe.length.toLong() }
            if (retained > MAX_RECIPE_BYTES) return@withRecipe reject(Rejection.LIMIT)
            replaceItem(
                item.copy(head = Revision(revisionId, recipe), undo = freeze(item.undo + item.head), redo = emptyList()),
                recipeBytes = retained, usedIds = state.usedIds + revisionId
            )
        }
    }

    fun undo(itemId: UUID, expectedVersion: Long): Update {
        val item = item(itemId) ?: return reject(Rejection.MISSING)
        if (item.version != expectedVersion) return reject(Rejection.STALE)
        val previous = item.undo.lastOrNull() ?: return reject(Rejection.EMPTY_HISTORY)
        return replaceItem(item.copy(
            head = previous, undo = freeze(item.undo.dropLast(1)), redo = freeze(item.redo + item.head)
        ))
    }

    fun redo(itemId: UUID, expectedVersion: Long): Update {
        val item = item(itemId) ?: return reject(Rejection.MISSING)
        if (item.version != expectedVersion) return reject(Rejection.STALE)
        val next = item.redo.lastOrNull() ?: return reject(Rejection.EMPTY_HISTORY)
        return replaceItem(item.copy(
            head = next, undo = freeze(item.undo + item.head), redo = freeze(item.redo.dropLast(1))
        ))
    }

    fun createFolder(id: UUID, name: String, parentId: UUID? = null): Update {
        if (state.folders.size >= MAX_FOLDERS) return reject(Rejection.LIMIT)
        idFailure(listOf(id))?.let { return reject(it) }
        if (parentId != null && parentId !in state.folders) return reject(Rejection.MISSING)
        val label = normalizeLabel(name, MAX_NAME_CHARS) ?: return reject(Rejection.INVALID_METADATA)
        val folder = Folder(id, 1, label, parentId)
        if (hasFolderNameConflict(folder)) return reject(Rejection.FOLDER_CONFLICT)
        return accepted(state.copy(folders = state.folders + (id to folder), usedIds = state.usedIds + id))
    }

    fun updateFolder(id: UUID, expectedVersion: Long, name: String, parentId: UUID?): Update {
        val folder = folder(id) ?: return reject(Rejection.MISSING)
        if (folder.version != expectedVersion) return reject(Rejection.STALE)
        if (parentId != null && parentId !in state.folders) return reject(Rejection.MISSING)
        val label = normalizeLabel(name, MAX_NAME_CHARS) ?: return reject(Rejection.INVALID_METADATA)
        val changed = folder.copy(name = label, parentId = parentId)
        if (changed == folder) return acceptSame()
        if (hasFolderNameConflict(changed) || generateSequence(parentId) { state.folders[it]?.parentId }.any { it == id })
            return reject(Rejection.FOLDER_CONFLICT)
        if (folder.version == Long.MAX_VALUE) return reject(Rejection.LIMIT)
        return accepted(state.copy(folders = state.folders + (id to changed.copy(version = folder.version + 1))))
    }

    fun deleteEmptyFolder(id: UUID, expectedVersion: Long): Update {
        val folder = folder(id) ?: return reject(Rejection.MISSING)
        if (folder.version != expectedVersion) return reject(Rejection.STALE)
        if (state.folders.values.any { it.parentId == id } || state.items.values.any { it.folderId == id })
            return reject(Rejection.FOLDER_NOT_EMPTY)
        return accepted(state.copy(folders = state.folders - id))
    }

    fun moveItemToFolder(itemId: UUID, expectedVersion: Long, folderId: UUID?): Update {
        val item = item(itemId) ?: return reject(Rejection.MISSING)
        if (item.version != expectedVersion) return reject(Rejection.STALE)
        if (folderId != null && folderId !in state.folders) return reject(Rejection.MISSING)
        if (folderId == item.folderId) return acceptSame()
        return replaceItem(item.copy(folderId = folderId))
    }

    internal fun moveItemsToFolder(expected: List<Item>, destination: Folder?): Update {
        if (expected.size < 2 || expected.map { it.id }.toSet().size != expected.size)
            return reject(Rejection.FOLDER_CONFLICT)
        if (destination != null && folder(destination.id) != destination) return reject(Rejection.STALE)
        val updated = mutableMapOf<UUID, Item>()
        for (target in expected) {
            val current = item(target.id) ?: return reject(Rejection.MISSING)
            if (current != target) return reject(Rejection.STALE)
            if (current.folderId == destination?.id) continue
            if (current.version == Long.MAX_VALUE) return reject(Rejection.LIMIT)
            updated[current.id] = current.copy(folderId = destination?.id, version = current.version + 1)
        }
        if (updated.isEmpty()) return acceptSame()
        return accepted(state.copy(items = state.items + updated))
    }

    private fun hasFolderNameConflict(folder: Folder): Boolean = state.folders.values.any {
        it.id != folder.id && it.parentId == folder.parentId && it.name.equals(folder.name, ignoreCase = true)
    }

    fun createCollection(id: UUID, name: String): Update = createCollectionRecord(id, name, null)

    fun createSmartCollection(id: UUID, name: String, rule: SmartRule): Update {
        val normalized = normalizedRule(rule) ?: return reject(Rejection.INVALID_METADATA)
        return createCollectionRecord(id, name, normalized)
    }

    private fun createCollectionRecord(id: UUID, name: String, rule: SmartRule?): Update {
        if (state.collections.size >= MAX_COLLECTIONS) return reject(Rejection.LIMIT)
        idFailure(listOf(id))?.let { return reject(it) }
        val label = normalizeLabel(name, MAX_NAME_CHARS) ?: return reject(Rejection.INVALID_METADATA)
        return accepted(state.copy(
            collections = state.collections + (id to Collection(id, 1, label, rule = rule)),
            usedIds = state.usedIds + id
        ))
    }

    fun updateSmartCollection(id: UUID, expectedVersion: Long, name: String, rule: SmartRule): Update {
        val collection = collection(id) ?: return reject(Rejection.MISSING)
        if (collection.version != expectedVersion) return reject(Rejection.STALE)
        if (collection.rule == null) return reject(Rejection.WRONG_COLLECTION_KIND)
        val label = normalizeLabel(name, MAX_NAME_CHARS) ?: return reject(Rejection.INVALID_METADATA)
        val normalized = normalizedRule(rule) ?: return reject(Rejection.INVALID_METADATA)
        if (label == collection.name && normalized == collection.rule) return acceptSame()
        return replaceCollection(collection.copy(name = label, rule = normalized))
    }

    fun deleteSmartCollection(id: UUID, expectedVersion: Long): Update {
        val collection = collection(id) ?: return reject(Rejection.MISSING)
        if (collection.version != expectedVersion) return reject(Rejection.STALE)
        if (collection.rule == null) return reject(Rejection.WRONG_COLLECTION_KIND)
        return accepted(state.copy(collections = state.collections - id))
    }

    fun deleteManualCollection(id: UUID, expectedVersion: Long): Update {
        val collection = collection(id) ?: return reject(Rejection.MISSING)
        if (collection.version != expectedVersion) return reject(Rejection.STALE)
        if (collection.rule != null) return reject(Rejection.WRONG_COLLECTION_KIND)
        return accepted(state.copy(
            collections = state.collections - id,
            membershipCount = state.membershipCount - collection.itemIds.size
        ))
    }

    fun renameCollection(id: UUID, expectedVersion: Long, name: String): Update {
        val collection = collection(id) ?: return reject(Rejection.MISSING)
        if (collection.version != expectedVersion) return reject(Rejection.STALE)
        val label = normalizeLabel(name, MAX_NAME_CHARS) ?: return reject(Rejection.INVALID_METADATA)
        if (label == collection.name) return acceptSame()
        return replaceCollection(collection.copy(name = label))
    }

    fun setMembership(collectionId: UUID, expectedVersion: Long, itemId: UUID, present: Boolean): Update {
        val collection = collection(collectionId) ?: return reject(Rejection.MISSING)
        if (collection.version != expectedVersion) return reject(Rejection.STALE)
        if (collection.rule != null) return reject(Rejection.WRONG_COLLECTION_KIND)
        if (itemId !in state.items) return reject(Rejection.MISSING)
        if ((itemId in collection.itemIds) == present) return acceptSame()
        val count = state.membershipCount + if (present) 1 else -1
        if (count > MAX_MEMBERSHIPS) return reject(Rejection.LIMIT)
        val members = if (present) collection.itemIds + itemId else collection.itemIds - itemId
        return replaceCollection(collection.copy(itemIds = freeze(members)), count)
    }

    fun addCollectionMembers(collectionId: UUID, expectedVersion: Long, itemVersions: Map<UUID, Long>): Update {
        val collection = collection(collectionId) ?: return reject(Rejection.MISSING)
        if (collection.version != expectedVersion) return reject(Rejection.STALE)
        if (collection.rule != null) return reject(Rejection.WRONG_COLLECTION_KIND)
        if (itemVersions.keys.any { it !in state.items }) return reject(Rejection.MISSING)
        if (itemVersions.any { (id, version) -> state.items.getValue(id).version != version }) {
            return reject(Rejection.STALE)
        }
        val added = itemVersions.keys - collection.itemIds
        if (added.isEmpty()) return acceptSame()
        val count = state.membershipCount + added.size
        if (count > MAX_MEMBERSHIPS) return reject(Rejection.LIMIT)
        // The stored collection version must exceed the number of members.
        return replaceCollection(collection.copy(itemIds = freeze(collection.itemIds + added)), count,
            versionAdvance = added.size.toLong())
    }

    /** Member order is retained. The first member represents the stack in the browser. */
    fun saveStack(id: UUID, expectedVersion: Long?, name: String, memberIds: List<UUID>): Update {
        val previous = if (expectedVersion == null) {
            if (state.stacks.size >= MAX_STACKS) return reject(Rejection.LIMIT)
            idFailure(listOf(id))?.let { return reject(it) }
            null
        } else {
            val existing = stack(id) ?: return reject(Rejection.MISSING)
            if (existing.version != expectedVersion) return reject(Rejection.STALE)
            existing
        }
        val label = normalizeLabel(name, MAX_NAME_CHARS) ?: return reject(Rejection.INVALID_METADATA)
        if (memberIds.size !in 2..MAX_STACK_MEMBERS) return reject(Rejection.STACK_MEMBERSHIP)
        val members = memberIds.toHashSet()
        if (members.size != memberIds.size) return reject(Rejection.STACK_MEMBERSHIP)
        if (members.any { it !in state.items }) return reject(Rejection.MISSING)
        if (state.stacks.values.any { it.id != id && it.memberIds.any(members::contains) }) {
            return reject(Rejection.STACK_MEMBERSHIP)
        }
        if (previous != null && previous.name == label && previous.memberIds == memberIds) return acceptSame()
        val version = previous?.version ?: 0L
        if (version == Long.MAX_VALUE) return reject(Rejection.LIMIT)
        val updated = Stack(id, version + 1, label, freeze(memberIds))
        return accepted(state.copy(stacks = state.stacks + (id to updated), usedIds = state.usedIds + id))
    }

    fun unstack(id: UUID, expectedVersion: Long): Update {
        val previous = stack(id) ?: return reject(Rejection.MISSING)
        if (previous.version != expectedVersion) return reject(Rejection.STALE)
        return accepted(state.copy(stacks = state.stacks - id))
    }

    private fun addItem(item: Item, ids: List<UUID>, sources: Map<UUID, SourceAsset>): Update {
        val retained = state.recipeBytes + item.head.recipe.length
        if (retained > MAX_RECIPE_BYTES) return reject(Rejection.LIMIT)
        return accepted(state.copy(
            sources = sources, items = state.items + (item.id to item), usedIds = state.usedIds + ids, recipeBytes = retained
        ))
    }

    private fun replaceItem(
        item: Item, recipeBytes: Long = state.recipeBytes, usedIds: Set<UUID> = state.usedIds
    ): Update {
        if (item.version == Long.MAX_VALUE) return reject(Rejection.LIMIT)
        return accepted(state.copy(
            items = state.items + (item.id to item.copy(version = item.version + 1)),
            recipeBytes = recipeBytes, usedIds = usedIds
        ))
    }

    private fun replaceCollection(
        collection: Collection, membershipCount: Int = state.membershipCount, versionAdvance: Long = 1L
    ): Update {
        if (collection.version > Long.MAX_VALUE - versionAdvance) return reject(Rejection.LIMIT)
        return accepted(state.copy(
            collections = state.collections +
                (collection.id to collection.copy(version = collection.version + versionAdvance)),
            membershipCount = membershipCount
        ))
    }

    private fun idFailure(ids: List<UUID>): Rejection? = when {
        nil in ids -> Rejection.INVALID_ID
        ids.toSet().size != ids.size || ids.any { it in state.usedIds } -> Rejection.ID_COLLISION
        state.usedIds.size + ids.size > MAX_ALLOCATED_IDS -> Rejection.LIMIT
        else -> null
    }

    private fun withRecipe(document: EditDocument, update: (String) -> Update): Update {
        val recipe = try {
            EditDocumentCodec.encodeBounded(document, MAX_RECIPE_CHARS)
        } catch (_: EditDocumentCodec.RecipeTooLarge) {
            return reject(Rejection.LIMIT)
        }
        if (EditDocumentCodec.decode(recipe) != document) return reject(Rejection.INVALID_RECIPE)
        return update(recipe)
    }

    private fun accepted(updated: State): Update.Accepted = Update.Accepted(RegularCatalog(updated))

    private fun acceptSame(): Update.Accepted = Update.Accepted(this)

    private fun reject(reason: Rejection): Update.Rejected = Update.Rejected(reason)

    private data class State(
        val sources: Map<UUID, SourceAsset> = emptyMap(),
        val items: Map<UUID, Item> = emptyMap(),
        val collections: Map<UUID, Collection> = emptyMap(),
        val usedIds: Set<UUID> = emptySet(),
        val recipeBytes: Long = 0,
        val membershipCount: Int = 0,
        val stacks: Map<UUID, Stack> = emptyMap(),
        val folders: Map<UUID, Folder> = emptyMap()
    )

    companion object {
        const val MAX_SOURCES = 512
        const val MAX_ITEMS = 512
        const val MAX_COLLECTIONS = 128
        const val MAX_FOLDERS = 128
        const val MAX_STACKS = MAX_ITEMS / 2
        const val MAX_STACK_MEMBERS = 32
        const val MAX_MEMBERSHIPS = 16_384
        const val MAX_TAGS_PER_ITEM = 32
        const val MAX_REVISIONS_PER_ITEM = 41
        const val MAX_RECIPE_CHARS = EditDocumentCodec.MAX_ENCODED_CHARS
        const val MAX_RECIPE_BYTES = 32L * 1024 * 1024
        const val MAX_ALLOCATED_IDS = 32_768
        const val MAX_NAME_CHARS = 120
        const val MAX_DESCRIPTION_CHARS = 2_048
        const val MAX_COPYRIGHT_NOTICE_CHARS = 2_048
        const val MAX_CREATORS_PER_ITEM = 16
        const val MAX_CREATOR_CHARS = 120
        const val MAX_HEADLINE_BYTES = 256
        const val MAX_TAG_CHARS = 48
        const val MAX_URI_CHARS = 4096
        private val sha256Pattern = Regex("[a-f0-9]{64}")
        private val nil = UUID(0, 0)

        fun empty(): RegularCatalog = RegularCatalog(State())

        /** Restores only a complete, canonical snapshot within the live operation bounds. */
        internal fun adopt(snapshot: Snapshot, checkActive: () -> Unit = {}): RegularCatalog {
            require(snapshot.sources.size <= MAX_SOURCES && snapshot.items.size <= MAX_ITEMS &&
                snapshot.collections.size <= MAX_COLLECTIONS && snapshot.stacks.size <= MAX_STACKS &&
                snapshot.allocatedIds.size <= MAX_ALLOCATED_IDS) {
                "Catalog snapshot exceeds its record bounds."
            }
            require(nil !in snapshot.allocatedIds) { "A catalog identity cannot be nil." }
            val liveIds = HashSet<UUID>()
            fun claim(id: UUID) {
                require(id in snapshot.allocatedIds && liveIds.add(id)) {
                    "Catalog identity is duplicated or was never allocated."
                }
            }

            val sources = LinkedHashMap<UUID, SourceAsset>()
            for (source in snapshot.sources) {
                checkActive()
                claim(source.id)
                require(source.byteLength > 0 && sha256Pattern.matches(source.sha256) &&
                    normalizeUri(source.uri) == source.uri) { "Catalog source identity is invalid or noncanonical." }
                source.precisionIdentity()
                sources[source.id] = source
            }

            require(snapshot.folders.size <= MAX_FOLDERS) { "Catalog folders exceed their bound." }
            val folders = LinkedHashMap<UUID, Folder>()
            for (folder in snapshot.folders) {
                checkActive()
                claim(folder.id)
                require(folder.version > 0 && normalizeLabel(folder.name, MAX_NAME_CHARS) == folder.name &&
                    folders.values.none {
                        it.parentId == folder.parentId && it.name.equals(folder.name, ignoreCase = true)
                    }) { "Catalog folder name or version is invalid." }
                folders[folder.id] = folder
            }
            for (folder in folders.values) {
                checkActive()
                val ancestors = hashSetOf(folder.id)
                var parent = folder.parentId
                while (parent != null) {
                    require(ancestors.add(parent)) { "Catalog folders cannot contain a cycle." }
                    parent = requireNotNull(folders[parent]) { "Catalog folder has no parent." }.parentId
                }
            }

            val items = LinkedHashMap<UUID, Item>()
            val ownedSources = HashSet<UUID>()
            var recipeBytes = 0L
            for (item in snapshot.items) {
                checkActive()
                claim(item.id)
                require(item.sourceAssetId in sources) { "A catalog item references an unknown source." }
                require(item.folderId == null || item.folderId in folders) { "A catalog item references an unknown folder." }
                ownedSources += item.sourceAssetId
                val origin = item.origin
                if (origin is ItemOrigin.VirtualCopy) {
                    require(items[origin.sourceItemId]?.sourceAssetId == item.sourceAssetId) {
                        "A catalog copy lineage must reference an earlier item of the same source."
                    }
                }
                val metadata = normalizedMetadata(item.metadata)
                require(metadata != null && metadata == item.metadata) { "Catalog item metadata is noncanonical." }
                require(item.undo.size.toLong() + item.redo.size + 1 <= MAX_REVISIONS_PER_ITEM &&
                    item.version >= 1L + item.undo.size + 2L * item.redo.size) {
                    "Catalog revision history exceeds its bounds or has an invalid version."
                }
                var prior: String? = null
                for (revision in item.undo + item.head + item.redo.asReversed()) {
                    checkActive()
                    claim(revision.id)
                    val recipe = revision.recipe
                    require(recipe.length in 1..MAX_RECIPE_CHARS && recipe != prior) {
                        "Catalog recipe is invalid or repeats its previous revision."
                    }
                    recipeBytes += recipe.length
                    require(recipeBytes <= MAX_RECIPE_BYTES) { "Catalog recipes exceed their aggregate bound." }
                    val document = EditDocumentCodec.decode(recipe)
                    require(document != null && EditDocumentCodec.encodeBounded(document, MAX_RECIPE_CHARS) == recipe) {
                        "Catalog recipe is invalid or noncanonical."
                    }
                    prior = recipe
                }
                items[item.id] = item.copy(metadata = metadata, undo = freeze(item.undo), redo = freeze(item.redo))
            }
            require(ownedSources.size == sources.size) { "A catalog source has no owning item." }

            val collections = LinkedHashMap<UUID, Collection>()
            var membershipCount = 0
            for (collection in snapshot.collections) {
                checkActive()
                claim(collection.id)
                require(normalizeLabel(collection.name, MAX_NAME_CHARS) == collection.name &&
                    collection.itemIds.size <= MAX_ITEMS && collection.version > collection.itemIds.size &&
                    collection.itemIds.all { it in items }) { "Catalog collection membership or version is invalid." }
                val rule = collection.rule?.let {
                    val normalized = normalizedRule(it)
                    require(normalized != null && normalized == it && collection.itemIds.isEmpty()) {
                        "Catalog smart collection rule or membership is invalid."
                    }
                    normalized
                }
                membershipCount += collection.itemIds.size
                require(membershipCount <= MAX_MEMBERSHIPS) { "Catalog memberships exceed their aggregate bound." }
                collections[collection.id] = collection.copy(itemIds = freeze(collection.itemIds), rule = rule)
            }
            val stacks = LinkedHashMap<UUID, Stack>()
            val stackedItems = HashSet<UUID>()
            for (stack in snapshot.stacks) {
                checkActive()
                claim(stack.id)
                require(stack.version > 0 && normalizeLabel(stack.name, MAX_NAME_CHARS) == stack.name &&
                    stack.memberIds.size in 2..MAX_STACK_MEMBERS &&
                    stack.memberIds.all { it in items && stackedItems.add(it) }) {
                    "Catalog stack membership or version is invalid."
                }
                stacks[stack.id] = stack.copy(memberIds = freeze(stack.memberIds))
            }
            checkActive()
            return RegularCatalog(State(sources, items, collections, freeze(snapshot.allocatedIds),
                recipeBytes, membershipCount, stacks, folders))
        }

        private fun normalizeUri(raw: String): String? {
            if (raw.length !in 1..MAX_URI_CHARS || !Charsets.UTF_8.newEncoder().canEncode(raw)) return null
            val uri = try {
                URI(raw)
            } catch (_: URISyntaxException) {
                return null
            }
            if (!uri.scheme.equals("content", ignoreCase = true) || uri.isOpaque ||
                uri.rawAuthority.isNullOrBlank() || uri.rawFragment != null) return null
            // Android content URI normalization changes only the scheme. Providers own the path and query.
            return "content" + raw.substring(uri.scheme.length)
        }

        private fun normalizedMetadata(metadata: Metadata): Metadata? {
            if (metadata.rating !in 0..5) return null
            val name = normalizeLabel(metadata.name, MAX_NAME_CHARS) ?: return null
            val tags = normalizeTags(metadata.tags) ?: return null
            val description = normalizeDescription(metadata.description) ?: return null
            val creditLine = metadata.creditLine?.let { normalizeCreditLine(it) ?: return null }
            val copyright = metadata.copyrightNotice?.let { normalizeCopyrightNotice(it) ?: return null }
            val creators = metadata.creators?.let { normalizeCreators(it) ?: return null }
            val headline = metadata.headline?.let { normalizeHeadline(it) ?: return null }
            return metadata.copy(name = name, tags = tags, description = description, creditLine = creditLine,
                copyrightNotice = copyright, creators = creators, headline = headline)
        }

        private fun normalizedRule(rule: SmartRule): SmartRule? {
            if (rule.minimumRating !in 0..5) return null
            val tags = normalizeTags(rule.requiredTags) ?: return null
            val search = rule.searchText
            if (search.isNotEmpty() && (search.length > MAX_NAME_CHARS || search.any(Char::isISOControl) ||
                    !Charsets.UTF_8.newEncoder().canEncode(search))) return null
            val normalizedSearch = search.trim()
            return rule.copy(requiredTags = tags, searchText = normalizedSearch,
                matchAnyTag = rule.matchAnyTag && tags.size > 1,
                searchMetadata = rule.searchMetadata && normalizedSearch.isNotEmpty())
        }

        internal fun normalizeDescription(raw: String): String? = normalizeMultilineMetadata(raw, MAX_DESCRIPTION_CHARS)

        internal fun normalizeCopyrightNotice(raw: String): String? =
            normalizeMultilineMetadata(raw, MAX_COPYRIGHT_NOTICE_CHARS)

        private fun normalizeMultilineMetadata(raw: String, maxChars: Int): String? {
            if (raw.length > maxChars) return null
            val text = raw.replace("\r\n", "\n").replace('\r', '\n')
            return text.takeIf {
                it.none { char ->
                    (char.isISOControl() && char != '\n' && char != '\t') || char == '\uFFFE' || char == '\uFFFF'
                } && Charsets.UTF_8.newEncoder().canEncode(it)
            }
        }

        internal fun normalizeCreditLine(raw: String): String? =
            raw.trim().takeIf { it.isEmpty() || RegularJpegRights.validCredit(it) }

        internal fun normalizeHeadline(raw: String): String? {
            if (raw.length > MAX_HEADLINE_BYTES ||
                raw.any { it.isISOControl() || it == '\uFFFE' || it == '\uFFFF' } ||
                !Charsets.UTF_8.newEncoder().canEncode(raw)
            ) return null
            return raw.trim().takeIf { it.encodeToByteArray().size <= MAX_HEADLINE_BYTES }
        }

        internal fun normalizeCreators(creators: List<String>): List<String>? {
            if (creators.size > MAX_CREATORS_PER_ITEM) return null
            val seen = HashSet<String>()
            return freeze(creators.map { raw ->
                if (raw.length > MAX_CREATOR_CHARS || raw.any { it.isISOControl() || it == '\uFFFE' || it == '\uFFFF' }) {
                    return null
                }
                val name = normalizeLabel(raw, MAX_CREATOR_CHARS) ?: return null
                if (!seen.add(name)) return null
                name
            })
        }

        internal fun normalizeTags(tags: Set<String>): Set<String>? {
            if (tags.size > MAX_TAGS_PER_ITEM) return null
            val normalized = LinkedHashSet<String>()
            for (tag in tags) {
                val label = normalizeLabel(tag, MAX_TAG_CHARS)?.lowercase(Locale.ROOT) ?: return null
                if (label.length > MAX_TAG_CHARS) return null
                normalized += label
            }
            return freeze(normalized)
        }

        private fun normalizeLabel(raw: String, limit: Int): String? {
            val label = raw.trim()
            return label.takeIf {
                it.length in 1..limit && it.none(Char::isISOControl) && Charsets.UTF_8.newEncoder().canEncode(it)
            }
        }

        private fun <T> freeze(values: List<T>): List<T> = Collections.unmodifiableList(ArrayList(values))

        private fun <T> freeze(values: Set<T>): Set<T> = Collections.unmodifiableSet(LinkedHashSet(values))
    }
}

private fun String.canonicalSearchText(): String = Normalizer.normalize(this, Normalizer.Form.NFC)

private fun RegularCatalog.Metadata.matchesSearch(text: String, includeMetadata: Boolean): Boolean {
    fun String.matches() = canonicalSearchText().contains(text, ignoreCase = true)
    if (text.isEmpty() || name.matches() || tags.any { it.matches() }) return true
    return includeMetadata && (description.matches() || headline?.matches() == true ||
        creditLine?.matches() == true || copyrightNotice?.matches() == true ||
        creators.orEmpty().any { it.matches() })
}
