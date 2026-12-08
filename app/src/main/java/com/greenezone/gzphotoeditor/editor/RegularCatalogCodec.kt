package com.greenezone.gzphotoeditor.editor

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID

/** Canonical catalog wire format. The checked SHA-256 footer covers every preceding byte. */
internal object RegularCatalogCodec {
    const val MAX_WIRE_BYTES = 48L * 1024 * 1024
    private const val MAGIC = 0x475A5243 // GZRC
    private const val LEGACY_VERSION = 1
    private const val ITEM_ORIGIN_VERSION = 2
    private const val SMART_COLLECTION_VERSION = 3
    private const val PHOTO_STACK_VERSION = 4
    private const val FAVORITES_VERSION = 5
    private const val COLOR_LABELS_VERSION = 6
    private const val DESCRIPTION_VERSION = 7
    private const val CREDIT_VERSION = 8
    private const val PNG16_SOURCE_VERSION = 9
    private const val BAYER_DNG_SOURCE_VERSION = 10
    private const val DISPLAY_P3_PNG16_SOURCE_VERSION = 11
    private const val SMART_SEARCH_VERSION = 12
    private const val COPYRIGHT_NOTICE_VERSION = 13
    private const val CREATORS_VERSION = 14
    private const val HEADLINE_VERSION = 15
    private const val TIFF16_SOURCE_VERSION = 16
    private const val SMART_ANY_TAG_VERSION = 17
    private const val SMART_METADATA_SEARCH_VERSION = 18
    private const val LINEAR_DNG_SOURCE_VERSION = 19
private const val CAMERA_RAW_SOURCE_VERSION = 20
private const val FOLDER_VERSION = 21
    private const val SHA_BYTES = 32
    private const val MIN_WIRE_BYTES = 54L
    private const val HEX = "0123456789abcdef"

    data class Identity(val payloadSha256: String, val byteLength: Long) {
        init {
            require(payloadSha256.length == SHA_BYTES * 2 && payloadSha256.all { it in HEX } &&
                byteLength in MIN_WIRE_BYTES..MAX_WIRE_BYTES) { "Invalid catalog identity." }
        }
    }

    data class Decoded(val catalog: RegularCatalog, val identity: Identity)

    class Malformed(message: String, cause: Throwable? = null) : IOException(message, cause)

    class Stale : IOException("The stored catalog has changed.")

    /** Writes one complete snapshot. The caller owns and publishes the staged stream. */
    fun write(catalog: RegularCatalog, destination: OutputStream, checkActive: () -> Unit = {}): Identity {
        checkActive()
        val snapshot = catalog.dehydrate()
        val counter = BoundedOutput(destination)
        val hash = MessageDigest.getInstance("SHA-256")
        val digesting = DigestOutputStream(counter, hash)
        val output = DataOutputStream(digesting)
        val version = when {
            snapshot.folders.isNotEmpty() -> FOLDER_VERSION
            snapshot.sources.any { it.rawCamera != null } -> CAMERA_RAW_SOURCE_VERSION
            snapshot.sources.any { it.linearDng != null } -> LINEAR_DNG_SOURCE_VERSION
            snapshot.collections.any { it.rule?.searchMetadata == true } -> SMART_METADATA_SEARCH_VERSION
            snapshot.collections.any { it.rule?.matchAnyTag == true } -> SMART_ANY_TAG_VERSION
            snapshot.sources.any { it.tiff16 != null } -> TIFF16_SOURCE_VERSION
            snapshot.items.any { it.metadata.headline != null } -> HEADLINE_VERSION
            snapshot.items.any { it.metadata.creators != null } -> CREATORS_VERSION
            snapshot.items.any { it.metadata.copyrightNotice != null } -> COPYRIGHT_NOTICE_VERSION
            snapshot.collections.any { it.rule?.searchText?.isNotEmpty() == true } -> SMART_SEARCH_VERSION
            snapshot.sources.any { it.png16DisplayP3 != null } -> DISPLAY_P3_PNG16_SOURCE_VERSION
            snapshot.sources.any { it.bayerDng != null } -> BAYER_DNG_SOURCE_VERSION
            snapshot.sources.any { it.png16Srgb != null } -> PNG16_SOURCE_VERSION
            snapshot.items.any { it.metadata.creditLine != null } -> CREDIT_VERSION
            snapshot.items.any { it.metadata.description.isNotEmpty() } -> DESCRIPTION_VERSION
            snapshot.items.any { it.metadata.colorLabel != null } ||
                snapshot.collections.any { it.rule?.colorLabel != null } -> COLOR_LABELS_VERSION
            snapshot.items.any { it.metadata.favorite } ||
                snapshot.collections.any { it.rule?.favoritesOnly == true } -> FAVORITES_VERSION
            snapshot.stacks.isNotEmpty() -> PHOTO_STACK_VERSION
            snapshot.collections.any { it.rule != null } -> SMART_COLLECTION_VERSION
            else -> ITEM_ORIGIN_VERSION
        }
        output.writeInt(MAGIC)
        output.writeShort(version)

        // Sets and source records have a fixed order. Item, collection and history order is retained.
        output.writeInt(snapshot.sources.size)
        for (source in snapshot.sources.sortedBy { it.id }) {
            checkActive()
            output.uuid(source.id)
            output.text(source.uri)
            output.writeLong(source.byteLength)
            output.write(source.sha256.fromHex())
            if (version >= PNG16_SOURCE_VERSION) {
                val png = source.png16Srgb
                val raw = source.bayerDng
                val linear = source.linearDng
                val p3 = source.png16DisplayP3
                val tiff = source.tiff16
                val camera = source.rawCamera
                when {
                    camera != null -> {
                        output.writeByte(6)
                        output.text(camera.format.name)
                    }
                    png != null -> {
                        output.writeByte(1)
                        output.writeInt(png.width)
                        output.writeInt(png.height)
                    }
                    raw != null -> {
                        output.writeByte(2)
                        output.writeInt(raw.width)
                        output.writeInt(raw.height)
                    }
                    linear != null -> {
                        output.writeByte(5)
                        output.writeInt(linear.width)
                        output.writeInt(linear.height)
                    }
                    p3 != null -> {
                        output.writeByte(3)
                        output.writeInt(p3.width)
                        output.writeInt(p3.height)
                    }
                    tiff != null -> {
                        output.writeByte(4)
                        output.writeInt(tiff.width)
                        output.writeInt(tiff.height)
                        output.writeByte(if (tiff.profile == RegularWorkingProfile.DISPLAY_P3) 1 else 0)
                    }
                    else -> output.writeByte(0)
                }
            }
        }

        output.writeInt(snapshot.items.size)
        for (item in snapshot.items) {
            checkActive()
            output.uuid(item.id)
            output.uuid(item.sourceAssetId)
            output.writeLong(item.version)
            when (val origin = item.origin) {
                RegularCatalog.ItemOrigin.Original -> output.writeByte(0)
                is RegularCatalog.ItemOrigin.VirtualCopy -> {
                    output.writeByte(1)
                    output.uuid(origin.sourceItemId)
                }
                RegularCatalog.ItemOrigin.Unrecorded -> output.writeByte(2)
            }
            if (version >= FOLDER_VERSION) {
                output.writeBoolean(item.folderId != null)
                item.folderId?.let { output.uuid(it) }
            }
            val metadata = item.metadata
            output.text(metadata.name)
            output.writeByte(metadata.rating)
            output.writeByte(flagCode(metadata.flag))
            if (version >= FAVORITES_VERSION) output.writeByte(if (metadata.favorite) 1 else 0)
            if (version >= COLOR_LABELS_VERSION) output.writeByte(metadata.colorLabel?.code ?: 0)
            if (version >= DESCRIPTION_VERSION) {
                output.writeBoolean(metadata.description.isNotEmpty())
                if (metadata.description.isNotEmpty()) output.text(metadata.description)
            }
            if (version >= CREDIT_VERSION) {
                val creditLine = metadata.creditLine
                // Missing and explicitly cleared credit have different sidecar meanings.
                when {
                    creditLine == null -> output.writeByte(0)
                    creditLine.isEmpty() -> output.writeByte(2)
                    else -> {
                        output.writeByte(1)
                        output.text(creditLine)
                    }
                }
            }
            if (version >= COPYRIGHT_NOTICE_VERSION) {
                val notice = metadata.copyrightNotice
                when {
                    notice == null -> output.writeByte(0)
                    notice.isEmpty() -> output.writeByte(2)
                    else -> {
                        output.writeByte(1)
                        output.text(notice)
                    }
                }
            }
            if (version >= CREATORS_VERSION) {
                val creators = metadata.creators
                when {
                    creators == null -> output.writeByte(0)
                    creators.isEmpty() -> output.writeByte(2)
                    else -> {
                        output.writeByte(1)
                        output.writeInt(creators.size)
                        for (creator in creators) output.text(creator)
                    }
                }
            }
            if (version >= HEADLINE_VERSION) {
                val headline = metadata.headline
                when {
                    headline == null -> output.writeByte(0)
                    headline.isEmpty() -> output.writeByte(2)
                    else -> {
                        output.writeByte(1)
                        output.text(headline)
                    }
                }
            }
            output.tags(metadata.tags)
            output.writeInt(item.undo.size)
            output.writeInt(item.redo.size)
            output.revision(item.head)
            for (revision in item.undo) {
                checkActive()
                output.revision(revision)
            }
            for (revision in item.redo) {
                checkActive()
                output.revision(revision)
            }
        }

        output.writeInt(snapshot.collections.size)
        for (collection in snapshot.collections) {
            checkActive()
            output.uuid(collection.id)
            output.writeLong(collection.version)
            output.text(collection.name)
            val rule = collection.rule
            if (version >= SMART_COLLECTION_VERSION) output.writeByte(if (rule == null) 0 else 1)
            if (rule == null) {
                output.sortedIds(collection.itemIds, checkActive)
            } else {
                output.writeByte(rule.minimumRating)
                output.writeByte(rule.flag?.let { flagCode(it) + 1 } ?: 0)
                if (version >= FAVORITES_VERSION) output.writeByte(if (rule.favoritesOnly) 1 else 0)
                if (version >= COLOR_LABELS_VERSION) output.writeByte(rule.colorLabel?.code ?: 0)
                output.tags(rule.requiredTags)
                if (version >= SMART_SEARCH_VERSION) {
                    output.writeByte(if (rule.searchText.isEmpty()) 0 else 1)
                    if (rule.searchText.isNotEmpty()) output.text(rule.searchText)
                }
                if (version >= SMART_ANY_TAG_VERSION) output.writeByte(if (rule.matchAnyTag) 1 else 0)
                if (version >= SMART_METADATA_SEARCH_VERSION) output.writeByte(if (rule.searchMetadata) 1 else 0)
            }
        }
        if (version >= PHOTO_STACK_VERSION) {
            output.writeInt(snapshot.stacks.size)
            for (stack in snapshot.stacks) {
                checkActive()
                output.uuid(stack.id)
                output.writeLong(stack.version)
                output.text(stack.name)
                output.writeInt(stack.memberIds.size)
                for (member in stack.memberIds) {
                    checkActive()
                    output.uuid(member)
                }
            }
        }
        if (version >= FOLDER_VERSION) {
            output.writeInt(snapshot.folders.size)
            for (folder in snapshot.folders) {
                checkActive()
                output.uuid(folder.id)
                output.writeLong(folder.version)
                output.text(folder.name)
                output.writeBoolean(folder.parentId != null)
                folder.parentId?.let { output.uuid(it) }
            }
        }
        output.sortedIds(snapshot.allocatedIds, checkActive)

        checkActive()
        val payload = hash.digest()
        digesting.on(false)
        output.write(payload)
        checkActive()
        return Identity(payload.hex(), counter.count)
    }

    /**
     * Reads and validates one complete stored snapshot before returning any state. If an exact
     * expected identity is supplied, another valid version is stale. The reader borrows the stream.
     */
    fun read(
        source: InputStream, expected: Identity? = null, checkActive: () -> Unit = {}
    ): Decoded = try {
        checkActive()
        val counter = BoundedInput(source)
        val hash = MessageDigest.getInstance("SHA-256")
        val digesting = DigestInputStream(BufferedInputStream(counter, 16 * 1024), hash)
        val input = DataInputStream(digesting)
        require(input.readInt() == MAGIC) { "Unknown catalog format." }
        val version = input.readUnsignedShort()
        require(version in LEGACY_VERSION..FOLDER_VERSION) { "Unknown catalog version." }
        val wire = WireReader(input, version, checkActive)
        val snapshot = wire.readSnapshot()
        checkActive()
        val payload = hash.digest()
        digesting.on(false)
        val footer = ByteArray(SHA_BYTES).also(input::readFully)
        require(MessageDigest.isEqual(payload, footer)) { "Catalog checksum differs." }
        require(input.read() == -1) { "Unexpected bytes after the catalog checksum." }
        checkActive()
        val identity = Identity(payload.hex(), counter.count)
        val catalog = RegularCatalog.adopt(snapshot, checkActive)
        if (expected != null && identity != expected) throw Stale()
        Decoded(catalog, identity)
    } catch (error: EOFException) {
        throw Malformed("Truncated catalog.", error)
    } catch (error: CharacterCodingException) {
        throw Malformed("Catalog text is not UTF-8.", error)
    } catch (error: IllegalArgumentException) {
        throw Malformed(error.message ?: "Invalid catalog.", error)
    }

    private class WireReader(
        private val input: DataInputStream,
        private val version: Int,
        private val checkActive: () -> Unit
    ) {
        private var recipeBytes = 0L
        private var membershipCount = 0

        fun readSnapshot(): RegularCatalog.Snapshot {
            var previous: UUID? = null
            val sources = List(count(RegularCatalog.MAX_SOURCES)) {
                checkActive()
                val id = input.uuid()
                require(previous?.let { id > it } != false) { "Catalog sources are not in canonical order." }
                previous = id
                val uri = text(RegularCatalog.MAX_URI_CHARS)
                val byteLength = input.readLong()
                require(byteLength > 0) { "Invalid catalog source length." }
                val sha256 = ByteArray(SHA_BYTES).also(input::readFully).hex()
                val type = if (version >= PNG16_SOURCE_VERSION) input.readUnsignedByte() else 0
                when (type) {
                    0 -> RegularCatalog.SourceAsset(id, uri, sha256, byteLength)
                    1 -> RegularCatalog.SourceAsset(id, uri, sha256, byteLength,
                        png16Srgb = RegularCatalog.Png16Srgb(input.readInt(), input.readInt()))
                    2 -> {
                        require(version >= BAYER_DNG_SOURCE_VERSION) { "Invalid Catalog source type." }
                        RegularCatalog.SourceAsset(id, uri, sha256, byteLength,
                            bayerDng = RegularCatalog.BayerDng(input.readInt(), input.readInt()))
                    }
                    3 -> {
                        require(version >= DISPLAY_P3_PNG16_SOURCE_VERSION) { "Invalid Catalog source type." }
                        RegularCatalog.SourceAsset(id, uri, sha256, byteLength,
                            png16DisplayP3 = RegularCatalog.Png16DisplayP3(input.readInt(), input.readInt()))
                    }
                    4 -> {
                        require(version >= TIFF16_SOURCE_VERSION) { "Invalid Catalog source type." }
                        val width = input.readInt()
                        val height = input.readInt()
                        val profile = when (input.readUnsignedByte()) {
                            0 -> RegularWorkingProfile.SRGB
                            1 -> RegularWorkingProfile.DISPLAY_P3
                            else -> throw Malformed("Invalid Catalog TIFF16 profile.")
                        }
                        RegularCatalog.SourceAsset(id, uri, sha256, byteLength,
                            tiff16 = RegularCatalog.Tiff16(width, height, profile))
                    }
                    5 -> {
                        require(version >= LINEAR_DNG_SOURCE_VERSION) { "Invalid Catalog source type." }
                        RegularCatalog.SourceAsset(id, uri, sha256, byteLength,
                            linearDng = RegularCatalog.LinearDng(input.readInt(), input.readInt()))
                    }
                    6 -> {
                        require(version >= CAMERA_RAW_SOURCE_VERSION) { "Invalid Catalog source type." }
                        val name = text(64)
                        val camera = RegularRawCameraCapability.entries.singleOrNull { it.format.name == name }
                            ?: throw Malformed("Invalid Catalog camera RAW format.")
                        RegularCatalog.SourceAsset(id, uri, sha256, byteLength, rawCamera = camera)
                    }
                    else -> throw Malformed("Invalid Catalog source type.")
                }
            }
            require(version != CAMERA_RAW_SOURCE_VERSION || sources.any { it.rawCamera != null }) {
                "Catalog camera RAW version has no matching original."
            }
            require(version != PNG16_SOURCE_VERSION || sources.any { it.png16Srgb != null }) {
                "The Catalog contains no typed PNG16 source."
            }
            require(version != BAYER_DNG_SOURCE_VERSION || sources.any { it.bayerDng != null }) {
                "The Catalog contains no typed Bayer DNG source."
            }
            require(version != LINEAR_DNG_SOURCE_VERSION || sources.any { it.linearDng != null }) {
                "Catalog LinearRaw version has no matching original."
            }
            require(version != DISPLAY_P3_PNG16_SOURCE_VERSION || sources.any { it.png16DisplayP3 != null }) {
                "The Catalog contains no typed Display P3 PNG16 source."
            }
            require(version != TIFF16_SOURCE_VERSION || sources.any { it.tiff16 != null }) {
                "The Catalog contains no typed TIFF16 source."
            }
            val items = List(count(RegularCatalog.MAX_ITEMS)) { item() }
            val collections = List(count(RegularCatalog.MAX_COLLECTIONS)) { collection() }
            require(version != SMART_COLLECTION_VERSION || collections.any { it.rule != null }) {
                "Catalog smart collection version has no saved rule."
            }
            require(version != SMART_SEARCH_VERSION || collections.any { it.rule?.searchText?.isNotEmpty() == true }) {
                "Catalog smart search version has no saved text rule."
            }
            require(version != SMART_ANY_TAG_VERSION || collections.any { it.rule?.matchAnyTag == true }) {
                "Catalog any-tag version has no matching saved rule."
            }
            require(version != SMART_METADATA_SEARCH_VERSION || collections.any { it.rule?.searchMetadata == true }) {
                "A metadata-search Catalog needs a smart collection with metadata search enabled."
            }
            if (version == FAVORITES_VERSION) {
                require(items.any { it.metadata.favorite } || collections.any { it.rule?.favoritesOnly == true }) {
                    "Catalog favorites version has no favorite or saved favorites rule."
                }
            }
            if (version == COLOR_LABELS_VERSION) {
                require(items.any { it.metadata.colorLabel != null } || collections.any { it.rule?.colorLabel != null }) {
                    "Catalog color-label version has no labeled item or saved label rule."
                }
            }
            if (version == DESCRIPTION_VERSION) {
                require(items.any { it.metadata.description.isNotEmpty() }) {
                    "Catalog description version has no item description."
                }
            }
            if (version == CREDIT_VERSION) {
                require(items.any { it.metadata.creditLine != null }) { "Catalog credit version has no credit field." }
            }
            require(version != COPYRIGHT_NOTICE_VERSION || items.any { it.metadata.copyrightNotice != null }) {
                "Catalog copyright version has no copyright field."
            }
            require(version != CREATORS_VERSION || items.any { it.metadata.creators != null }) {
                "Catalog creators version has no creators field."
            }
            require(version != HEADLINE_VERSION || items.any { it.metadata.headline != null }) {
                "Catalog headline version has no headline field."
            }
            val stacks = if (version >= PHOTO_STACK_VERSION) {
                val stackCount = count(RegularCatalog.MAX_STACKS)
                require(version != PHOTO_STACK_VERSION || stackCount > 0) { "Catalog stack version has no saved stack." }
                List(stackCount) { stack() }
            } else emptyList()
            val folders = if (version >= FOLDER_VERSION) {
                val size = count(RegularCatalog.MAX_FOLDERS)
                require(size > 0) { "Catalog folder version has no folders." }
                List(size) {
                    checkActive()
                    val id = input.uuid()
                    val recordVersion = input.readLong()
                    val name = text(RegularCatalog.MAX_NAME_CHARS)
                    val parent = folderLink()
                    RegularCatalog.Folder(id, recordVersion, name, parent)
                }
            } else emptyList()
            val allocated = sortedIds(count(RegularCatalog.MAX_ALLOCATED_IDS))
            return RegularCatalog.Snapshot(sources, items, collections, allocated, stacks, folders)
        }

        private fun folderLink(): UUID? = when (input.readUnsignedByte()) {
            0 -> null
            1 -> input.uuid()
            else -> throw Malformed("Invalid catalog folder reference.")
        }

        private fun readColorLabel(): RegularCatalog.ColorLabel? {
            val code = input.readUnsignedByte()
            if (code == 0) return null
            return RegularCatalog.ColorLabel.entries.firstOrNull { it.code == code }
                ?: throw Malformed("Unknown catalog color label.")
        }

        private fun item(): RegularCatalog.Item {
            checkActive()
            val id = input.uuid()
            val source = input.uuid()
            val itemVersion = input.readLong()
            require(itemVersion > 0) { "Invalid catalog item version." }
            val origin = if (version == LEGACY_VERSION) RegularCatalog.ItemOrigin.Unrecorded else {
                when (input.readUnsignedByte()) {
                    0 -> RegularCatalog.ItemOrigin.Original
                    1 -> RegularCatalog.ItemOrigin.VirtualCopy(input.uuid())
                    2 -> RegularCatalog.ItemOrigin.Unrecorded
                    else -> throw Malformed("Unknown catalog item origin.")
                }
            }
            val folderId = if (version >= FOLDER_VERSION) folderLink() else null
            val name = text(RegularCatalog.MAX_NAME_CHARS)
            val rating = input.readUnsignedByte()
            require(rating in 0..5) { "Invalid catalog rating." }
            val flag = readFlag(input.readUnsignedByte())
            val favorite = version >= FAVORITES_VERSION && readFavorite()
            val colorLabel = if (version >= COLOR_LABELS_VERSION) readColorLabel() else null
            val description = if (version >= DESCRIPTION_VERSION) {
                when (input.readUnsignedByte()) {
                    0 -> ""
                    1 -> text(RegularCatalog.MAX_DESCRIPTION_CHARS)
                    else -> throw Malformed("Invalid catalog description presence.")
                }
            } else ""
            val creditLine = if (version >= CREDIT_VERSION) {
                when (input.readUnsignedByte()) {
                    0 -> null
                    1 -> text(RegularJpegRights.MAX_CREDIT)
                    2 -> ""
                    else -> throw Malformed("Invalid catalog credit presence.")
                }
            } else null
            val copyright = if (version >= COPYRIGHT_NOTICE_VERSION) {
                when (input.readUnsignedByte()) {
                    0 -> null
                    1 -> text(RegularCatalog.MAX_COPYRIGHT_NOTICE_CHARS).also {
                        require(it.isNotEmpty()) { "A cleared copyright notice must use the empty marker." }
                    }
                    2 -> ""
                    else -> throw Malformed("Invalid catalog copyright notice presence.")
                }
            } else null
            val creators = if (version >= CREATORS_VERSION) {
                when (input.readUnsignedByte()) {
                    0 -> null
                    1 -> {
                        val size = count(RegularCatalog.MAX_CREATORS_PER_ITEM)
                        require(size > 0) { "Cleared creators must use the empty marker." }
                        List(size) { text(RegularCatalog.MAX_CREATOR_CHARS) }
                    }
                    2 -> emptyList()
                    else -> throw Malformed("Invalid catalog creators presence.")
                }
            } else null
            val headline = if (version >= HEADLINE_VERSION) {
                when (input.readUnsignedByte()) {
                    0 -> null
                    1 -> text(RegularCatalog.MAX_HEADLINE_BYTES).also {
                        require(it.isNotEmpty()) { "A cleared headline must use the empty marker." }
                    }
                    2 -> ""
                    else -> throw Malformed("Invalid catalog headline presence.")
                }
            } else null
            val tags = tags()
            val undo = count(RegularCatalog.MAX_REVISIONS_PER_ITEM - 1)
            val redo = count(RegularCatalog.MAX_REVISIONS_PER_ITEM - undo - 1)
            val head = revision()
            return RegularCatalog.Item(
                id, source, itemVersion,
                RegularCatalog.Metadata(name, rating, flag, tags, favorite, colorLabel, description, creditLine, copyright,
                    creators, headline),
                head,
                List(undo) { revision() }, List(redo) { revision() }, origin, folderId
            )
        }

        private fun collection(): RegularCatalog.Collection {
            checkActive()
            val id = input.uuid()
            val recordVersion = input.readLong()
            require(recordVersion > 0) { "Invalid catalog collection version." }
            val name = text(RegularCatalog.MAX_NAME_CHARS)
            val kind = if (version >= SMART_COLLECTION_VERSION) input.readUnsignedByte() else 0
            return when (kind) {
                0 -> {
                    val count = count(minOf(RegularCatalog.MAX_ITEMS, RegularCatalog.MAX_MEMBERSHIPS - membershipCount))
                    membershipCount += count
                    RegularCatalog.Collection(id, recordVersion, name, sortedIds(count))
                }
                1 -> {
                    val rating = input.readUnsignedByte()
                    require(rating in 0..5) { "Invalid smart collection rating." }
                    val flagCode = input.readUnsignedByte()
                    val flag = if (flagCode == 0) null else readFlag(flagCode - 1)
                    val favoritesOnly = version >= FAVORITES_VERSION && readFavorite()
                    val colorLabel = if (version >= COLOR_LABELS_VERSION) readColorLabel() else null
                    val tags = tags()
                    val searchText = if (version >= SMART_SEARCH_VERSION) {
                        when (input.readUnsignedByte()) {
                            0 -> ""
                            1 -> text(RegularCatalog.MAX_NAME_CHARS)
                            else -> throw Malformed("Invalid Catalog smart search presence.")
                        }
                    } else ""
                    val anyTag = if (version >= SMART_ANY_TAG_VERSION) {
                        when (input.readUnsignedByte()) {
                            0 -> false
                            1 -> {
                                require(tags.size > 1) { "An any-tag rule needs multiple tags." }
                                true
                            }
                            else -> throw Malformed("Unknown Catalog tag matching mode.")
                        }
                    } else false
                    val searchMetadata = if (version >= SMART_METADATA_SEARCH_VERSION) {
                        when (input.readUnsignedByte()) {
                            0 -> false
                            1 -> {
                                require(searchText.isNotBlank()) { "Catalog metadata search needs a search term." }
                                true
                            }
                            else -> throw Malformed("Unknown Catalog metadata search mode.")
                        }
                    } else false
                    RegularCatalog.Collection(id, recordVersion, name,
                        rule = RegularCatalog.SmartRule(rating, flag, tags, favoritesOnly, colorLabel, searchText, anyTag,
                            searchMetadata))
                }
                else -> throw Malformed("Unknown catalog collection kind.")
            }
        }

        private fun readFavorite(): Boolean = when (input.readUnsignedByte()) {
            0 -> false
            1 -> true
            else -> throw Malformed("Unknown catalog favorites value.")
        }

        private fun stack(): RegularCatalog.Stack {
            checkActive()
            val id = input.uuid()
            val version = input.readLong()
            require(version > 0) { "Invalid catalog stack version." }
            val name = text(RegularCatalog.MAX_NAME_CHARS)
            val size = count(RegularCatalog.MAX_STACK_MEMBERS)
            require(size >= 2) { "A photo stack requires at least two photos." }
            val members = List(size) {
                checkActive()
                input.uuid()
            }
            return RegularCatalog.Stack(id, version, name, members)
        }

        private fun tags(): Set<String> {
            val tags = LinkedHashSet<String>()
            var previous: String? = null
            repeat(count(RegularCatalog.MAX_TAGS_PER_ITEM)) {
                val tag = text(RegularCatalog.MAX_TAG_CHARS)
                require(previous?.let { tag > it } != false) { "Catalog tags are not in canonical order." }
                tags += tag
                previous = tag
            }
            return tags
        }

        private fun revision(): RegularCatalog.Revision {
            checkActive()
            val id = input.uuid()
            val size = input.readInt()
            require(size in 1..RegularCatalog.MAX_RECIPE_CHARS &&
                size <= RegularCatalog.MAX_RECIPE_BYTES - recipeBytes) { "Catalog recipe exceeds its bounds." }
            recipeBytes += size
            val content = ByteArray(size).also(input::readFully)
            require(content.all { it >= 0 }) { "Catalog recipes must be ASCII." }
            return RegularCatalog.Revision(id, String(content, Charsets.US_ASCII))
        }

        private fun sortedIds(count: Int): Set<UUID> {
            val ids = LinkedHashSet<UUID>()
            var previous: UUID? = null
            repeat(count) {
                checkActive()
                val id = input.uuid()
                require(previous?.let { id > it } != false) { "Catalog UUIDs are not in canonical order." }
                ids += id
                previous = id
            }
            return ids
        }

        private fun count(limit: Int): Int = input.readInt().also {
            require(it in 0..limit) { "Catalog count exceeds its bounds." }
        }

        private fun text(maxChars: Int): String {
            val size = input.readInt()
            require(size in 1..maxChars * 3) { "Catalog text length exceeds its bounds." }
            val bytes = ByteArray(size).also(input::readFully)
            val text = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
            require(text.length <= maxChars) { "Catalog text length exceeds its bounds." }
            return text
        }
    }

    private class BoundedInput(private val source: InputStream) : InputStream() {
        var count = 0L
            private set

        override fun read(): Int {
            val value = source.read()
            if (value !in -1..255) throw Malformed("Invalid catalog stream read.")
            if (value != -1) record(1)
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val asked = minOf(length.toLong(), MAX_WIRE_BYTES - count + 1).toInt()
            val actual = source.read(buffer, offset, asked)
            if (actual !in -1..asked) throw Malformed("Invalid catalog stream read.")
            if (actual == 0) {
                val next = read()
                if (next == -1) return -1
                buffer[offset] = next.toByte()
                return 1
            }
            if (actual > 0) record(actual)
            return actual
        }

        private fun record(size: Int) {
            count += size
            if (count > MAX_WIRE_BYTES) throw Malformed("Catalog exceeds its wire size limit.")
        }
    }

    private class BoundedOutput(private val destination: OutputStream) : OutputStream() {
        var count = 0L
            private set

        override fun write(byte: Int) {
            reserve(1)
            destination.write(byte)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            reserve(length)
            destination.write(buffer, offset, length)
        }

        private fun reserve(size: Int) {
            if (size > MAX_WIRE_BYTES - count) throw Malformed("Catalog exceeds its wire size limit.")
            count += size
        }
    }

    private fun DataOutputStream.uuid(id: UUID) {
        writeLong(id.mostSignificantBits)
        writeLong(id.leastSignificantBits)
    }

    private fun DataInputStream.uuid(): UUID = UUID(readLong(), readLong())

    private fun DataOutputStream.text(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataOutputStream.tags(tags: Set<String>) {
        writeInt(tags.size)
        for (tag in tags.sorted()) text(tag)
    }

    private fun DataOutputStream.revision(revision: RegularCatalog.Revision) {
        uuid(revision.id)
        val recipe = revision.recipe.toByteArray(Charsets.US_ASCII)
        writeInt(recipe.size)
        write(recipe)
    }

    private fun DataOutputStream.sortedIds(ids: Set<UUID>, checkActive: () -> Unit) {
        writeInt(ids.size)
        for (id in ids.sorted()) {
            checkActive()
            uuid(id)
        }
    }

    private fun flagCode(flag: RegularCatalog.Flag): Int = when (flag) {
        RegularCatalog.Flag.UNFLAGGED -> 0
        RegularCatalog.Flag.PICKED -> 1
        RegularCatalog.Flag.REJECTED -> 2
    }

    private fun readFlag(code: Int): RegularCatalog.Flag = when (code) {
        0 -> RegularCatalog.Flag.UNFLAGGED
        1 -> RegularCatalog.Flag.PICKED
        2 -> RegularCatalog.Flag.REJECTED
        else -> throw Malformed("Unknown catalog flag.")
    }

    private fun ByteArray.hex(): String = buildString(size * 2) {
        for (byte in this@hex) {
            val value = byte.toInt() and 255
            append(HEX[value ushr 4])
            append(HEX[value and 15])
        }
    }

    private fun String.fromHex(): ByteArray = ByteArray(SHA_BYTES) { index ->
        ((HEX.indexOf(this[index * 2]) shl 4) or HEX.indexOf(this[index * 2 + 1])).toByte()
    }
}
