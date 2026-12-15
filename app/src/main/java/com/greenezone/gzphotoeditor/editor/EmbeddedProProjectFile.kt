package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** Native Pro current and Reset documents with exact, independently checked original assets. */
internal object EmbeddedProProjectFile {
    const val MIME = "application/vnd.greenezone.pro+gzpropack"
    const val MAX_BYTES = 120L * 1024 * 1024
    private val magic = "GZPRO-EMBEDDED-1\n".toByteArray(Charsets.US_ASCII)
    private val linkedMagic = "GZPRO-LINKED-1\n".toByteArray(Charsets.US_ASCII)
    const val MAX_LINKED_BYTES = 6_010_000L
    private const val MAX_PROJECT_BYTES = 6_000_512
    private const val MAX_METADATA = MAX_PROJECT_BYTES + 8_192
    private const val MAX_ASSET_BYTES = 112L * 1024 * 1024
    private const val MAX_ORIGINALS = ProMath.MAX_LAYERS * 2
    private const val MAX_ARTWORK = 128
    private const val SLOT_PREFIX = "content://pro-embedded-source.invalid/original/"
    private const val MAX_SOURCE_EDGE = 16_384
    private const val MAX_SOURCE_PIXELS = 64_000_000L
    private const val PROOF_EDGE = 256
    private const val PROOF_PIXELS = 256L * 256

    private data class Artwork(val sha256: String, val bytes: Long)

    internal class Recipe(
        val project: ProStore.SavedProject,
        val selectedLayerId: String?,
        internal val originals: List<ProMaskSourceRef>
    ) {
        fun relocate(sources: Map<String, String>): ProStore.SavedProject {
            require(sources.keys == originals.mapTo(mutableSetOf()) { it.sha256 })
            return remap(project) { uri -> sources.getValue(digestSlot(uri)) }
        }

        fun bindLinks(sources: Map<String, String>): ProStore.SavedProject {
            require(sources.values.toSet().size == sources.size)
            val relocated = relocate(sources)
            val byUri = originals.associateBy { sources.getValue(it.sha256) }
            fun bind(document: ProDocument): ProDocument = document.copy(layers = document.layers.map { layer ->
                if (layer.kind == ProLayerKind.IMAGE) layer.copy(originalIdentity = byUri.getValue(layer.uri))
                else layer
            })
            return ProStore.SavedProject(bind(relocated.document), bind(relocated.resetDocument))
        }

        fun usesOf(source: ProMaskSourceRef): Pair<List<String>, List<String>> {
            fun names(document: ProDocument) = document.layers.filter { layer ->
                layer.kind == ProLayerKind.IMAGE && digestSlot(layer.uri) == source.sha256
            }.map { it.name }
            return names(project.document) to names(project.resetDocument)
        }
    }

    private data class Manifest(val recipe: Recipe, val artwork: List<Artwork>) {
        val totalBytes: Long get() = recipe.originals.sumOf { it.bytes } + artwork.sumOf { it.bytes }
    }

    fun write(
        context: Context, project: ProStore.SavedProject, selectedLayerId: String?,
        output: OutputStream, checkActive: () -> Unit
    ) {
        val (recipe, uriByDigest) = capture(context, project, selectedLayerId, checkActive)
        val originals = recipe.originals
        val artworkStore = RegularCustomStickerStore(context)
        val artwork = artworkIds(context, project).associateWith { artworkStore.portable(it, checkActive) }
        val table = artwork.map { (id, source) -> Artwork(id, source.length) }
        val manifest = Manifest(recipe, table)
        if (manifest.totalBytes > MAX_ASSET_BYTES) throw assetLimit()

        val metadata = encodeManifest(manifest)
        if (context.cacheDir.usableSpace < metadata.size + manifest.totalBytes + EmbeddedProSources.STORAGE_RESERVE) {
            throw IOException("There is not enough storage to prepare the Pro project package.")
        }
        val archive = DataOutputStream(output)
        writeManifest(archive, magic, metadata)
        for (original in originals) {
            val input = context.contentResolver.openInputStream(uriByDigest.getValue(original.sha256))
                ?: throw IOException("An original photo could not be reopened.")
            input.use {
                transfer(it, archive, original.bytes, original.sha256, checkActive)
                if (it.read() != -1) throw IOException("An original photo changed while preparing the package.")
            }
        }
        for (item in table) artwork.getValue(item.sha256).source().use { input ->
            transfer(input, archive, item.bytes, item.sha256, checkActive)
            if (input.read() != -1) throw IOException("A custom sticker changed while preparing the package.")
        }
        archive.flush()
        checkActive()
    }

    private fun capture(
        context: Context, project: ProStore.SavedProject, selectedLayerId: String?, checkActive: () -> Unit
    ): Pair<Recipe, Map<String, Uri>> {
        requireStandalone(project)
        val photosByUri = photos(project).groupBy { it.uri }
        val referenceByUri = LinkedHashMap<String, ProMaskSourceRef>()
        val uriByDigest = LinkedHashMap<String, Uri>()
        var uniqueBytes = 0L
        for ((value, sameUri) in photosByUri) {
            checkActive()
            val uri = Uri.parse(value)
            requireSupportedSource(context, uri)
            val expected = (sameUri.flatMap { it.declaredPhotoSources() + listOfNotNull(it.originalIdentity) } + listOfNotNull(EmbeddedProSources.proof(context, uri))).distinct()
            if (expected.size > 1) throw IOException("The saved layers disagree about an original photo.")
            val expectedSource = expected.singleOrNull()
            val checked = try {
                ProOraSourceStore.snapshot(context, uri, expectedSource, checkActive)
                    ?.use { it.decode(PROOF_EDGE, PROOF_PIXELS, checkActive) }
            } catch (changed: ProMaskSource.Changed) {
                throw IOException("An imported layer no longer matches its original. Restore the original layer before exporting.", changed)
            }
            val decoded = checked ?: ProMaskSource.open(context, uri, PROOF_EDGE, PROOF_PIXELS, expectedSource, checkActive)
            val reference = try { decoded.source } finally { decoded.bitmap.recycle() }
            sameUri.forEach { validatePhoto(it, reference) }
            referenceByUri[value] = reference
            if (uriByDigest.putIfAbsent(reference.sha256, uri) == null) {
                uniqueBytes += reference.bytes
                if (uniqueBytes > MAX_ASSET_BYTES) throw assetLimit()
            }
        }
        val originals = referenceByUri.values.distinctBy { it.sha256 }.sortedBy { it.sha256 }
        check(originals.size <= MAX_ORIGINALS)
        val recipes = remap(project) { uri -> SLOT_PREFIX + referenceByUri.getValue(uri).sha256 }
        validateSelection(recipes.document, selectedLayerId)
        return Recipe(recipes, selectedLayerId, originals) to uriByDigest
    }

    fun writeLink(
        context: Context, project: ProStore.SavedProject, selectedLayerId: String?,
        output: OutputStream, checkActive: () -> Unit
    ) {
        requireLinkOwners(project)
        if (artworkIds(context, project).isNotEmpty()) {
            throw IOException("Use a Pro package with originals to carry custom sticker artwork.")
        }
        val (recipe, _) = capture(context, project, selectedLayerId, checkActive)
        val manifest = encodeManifest(Manifest(recipe, emptyList()))
        val archive = DataOutputStream(output)
        writeManifest(archive, linkedMagic, manifest)
        archive.flush()
        checkActive()
    }

    fun readLink(context: Context, stream: InputStream, checkActive: () -> Unit): Recipe {
        val input = DataInputStream(stream)
        val manifest = readManifest(context, input, checkActive, linkedMagic)
        requireLinkOwners(manifest.recipe.project)
        if (manifest.artwork.isNotEmpty()) throw IOException("A linked Pro project cannot contain custom artwork.")
        requireEnd(input, checkActive)
        return manifest.recipe
    }

    private fun writeManifest(output: DataOutputStream, signature: ByteArray, metadata: ByteArray) {
        output.write(signature)
        output.writeInt(metadata.size)
        output.write(hash(metadata))
        output.write(metadata)
    }

    fun verifyLinkOriginal(
        context: Context, uri: Uri, expected: ProMaskSourceRef, checkActive: () -> Unit
    ) {
        requireSupportedSource(context, uri)
        val image = ProMaskSource.open(context, uri, PROOF_EDGE, PROOF_PIXELS, expected, checkActive).bitmap
        image.recycle()
        checkActive()
    }

    /** Recheck the exact stage bytes and native envelope before journal publication. */
    fun verify(context: Context, stream: InputStream, checkActive: () -> Unit) {
        val input = DataInputStream(stream)
        val manifest = readManifest(context, input, checkActive)
        for (source in manifest.recipe.originals) transfer(input, null, source.bytes, source.sha256, checkActive)
        for (item in manifest.artwork) transfer(input, null, item.bytes, item.sha256, checkActive)
        requireEnd(input, checkActive)
    }

    /** Decode every staged photo and sticker before returning an installable transaction. */
    fun open(context: Context, stream: InputStream, checkActive: () -> Unit): EmbeddedProSources.Staged {
        val input = DataInputStream(stream.buffered(65_536))
        val manifest = readManifest(context, input, checkActive)
        val batch = EmbeddedProSources.reserve(context, manifest.recipe, manifest.totalBytes, checkActive)
        try {
            for (source in manifest.recipe.originals) {
                val file = batch.original(source.sha256)
                writeEntry(input, file, source.bytes, source.sha256, checkActive)
                val proof = ImagePipeline.decodeSource(ImageDecoder.createSource(file), PROOF_EDGE, PROOF_PIXELS) { w, h ->
                    if (source.size != ProPixelSize(w, h)) {
                        throw IOException("A packaged photo has different oriented dimensions.")
                    }
                }
                proof.recycle()
            }
            val stickerStore = RegularCustomStickerStore(context)
            for (item in manifest.artwork) {
                val file = batch.artwork(item.sha256)
                writeEntry(input, file, item.bytes, item.sha256, checkActive)
                stickerStore.validatePackaged(file, item.sha256, item.bytes, checkActive)
            }
            requireEnd(input, checkActive)
            batch.seal(checkActive)
            return batch
        } catch (failure: Throwable) {
            batch.close()
            throw failure
        }
    }

    private fun encodeManifest(manifest: Manifest): ByteArray {
        val (document, reset) = manifest.recipe.project
        val project = ProStore.encodeProject(document, reset)
        if (project.size !in 1..MAX_PROJECT_BYTES) throw IOException("The native Pro project is too large.")
        return ByteArrayOutputStream(project.size + 512).also { bytes ->
            val output = DataOutputStream(bytes)
            output.writeInt(project.size)
            output.write(project)
            output.writeUTF(manifest.recipe.selectedLayerId.orEmpty())
            output.writeInt(manifest.recipe.originals.size)
            for (source in manifest.recipe.originals) {
                output.writeDigest(source.sha256)
                output.writeLong(source.bytes)
                output.writeInt(source.size.width)
                output.writeInt(source.size.height)
            }
            output.writeInt(manifest.artwork.size)
            for (item in manifest.artwork) {
                output.writeDigest(item.sha256)
                output.writeLong(item.bytes)
            }
        }.toByteArray().also { require(it.size <= MAX_METADATA) }
    }

    private fun readManifest(
        context: Context, input: DataInputStream, checkActive: () -> Unit, signature: ByteArray = magic
    ): Manifest {
        checkActive()
        if (!input.readExactly(signature.size).contentEquals(signature)) {
            val format = if (signature === linkedMagic) "linked Pro project" else "native Pro project package"
            throw IOException("Choose a $format created by GZ Editor Pro.")
        }
        val count = input.readInt()
        if (count !in 1..MAX_METADATA) throw IOException("The Pro package manifest exceeds its size limit.")
        val expected = input.readExactly(32)
        val bytes = input.readExactly(count)
        checkActive()
        if (!MessageDigest.isEqual(expected, hash(bytes))) throw IOException("The Pro package manifest is damaged.")
        val metadata = DataInputStream(ByteArrayInputStream(bytes))
        val projectSize = metadata.readInt()
        if (projectSize !in 1..MAX_PROJECT_BYTES || projectSize >= count) {
            throw IOException("The Pro package contains an invalid native project.")
        }
        val native = metadata.readExactly(projectSize)
        val project = ProStore.decodeProject(native.toString(Charsets.UTF_8))
            ?: throw IOException("This native Pro project is unavailable or unsupported.")
        requireStandalone(project)
        if (!native.contentEquals(ProStore.encodeProject(project.document, project.resetDocument))) {
            throw IOException("The Pro package contains a noncanonical native project.")
        }
        val selectedLayerId = metadata.readUTF().ifEmpty { null }
        validateSelection(project.document, selectedLayerId)

        val originals = List(readCount(metadata, MAX_ORIGINALS)) {
            val sha = metadata.readExactly(32).hex()
            val reference = ProMaskSourceRef(sha, metadata.readLong(), ProPixelSize(metadata.readInt(), metadata.readInt()))
            validateSize(reference.size)
            reference
        }
        val artwork = List(readCount(metadata, MAX_ARTWORK)) {
            val sha = metadata.readExactly(32).hex()
            val size = metadata.readLong()
            if (size !in 1..RegularCustomStickerStore.MAX_ENCODED) throw assetLimit()
            Artwork(sha, size)
        }
        requireEnd(metadata, checkActive)
        val byDigest = originals.associateBy(ProMaskSourceRef::sha256)
        if (originals.map { it.sha256 } != byDigest.keys.sorted() ||
            artwork.map { it.sha256 } != artworkIds(context, project)) {
            throw IOException("The Pro package asset inventory is inconsistent.")
        }
        val layers = photos(project)
        if (layers.mapTo(mutableSetOf()) { digestSlot(it.uri) } != byDigest.keys) {
            throw IOException("The Pro package original list does not match the native layers.")
        }
        layers.forEach { validatePhoto(it, byDigest.getValue(digestSlot(it.uri))) }
        return Manifest(Recipe(project, selectedLayerId, originals), artwork).also {
            if (it.totalBytes > MAX_ASSET_BYTES) throw assetLimit()
        }
    }

    private fun requireStandalone(project: ProStore.SavedProject) {
        if (project.linkedWork != null || project.document.linkedFinishes.isNotEmpty() ||
            project.resetDocument.linkedFinishes.isNotEmpty()) {
            throw IOException("Save this linked work as a native project to retain its Regular lineage.")
        }
        if (!ProMath.valid(project.document) || (project.resetDocument.layers.isNotEmpty() &&
                !ProMath.valid(project.resetDocument))) {
            throw IOException("The Pro package requires a valid editable project and Reset state.")
        }
    }

    private fun requireLinkOwners(project: ProStore.SavedProject) {
        if (photos(project).any { it.layerId == null || it.nativePlacementId == null || it.sourceSize == null }) {
            throw IOException("A photo lacks stable source geometry. Use a Pro package with originals for this project.")
        }
    }

    private fun validateSelection(document: ProDocument, selection: String?) {
        if (selection != null && (!ProMath.validId(selection) || document.indexOfLayerId(selection) < 0)) {
            throw IOException("The Pro package contains an invalid selected layer.")
        }
    }

    private fun requireSupportedSource(context: Context, uri: Uri) {
        val authority = uri.authority
        if (uri.scheme != "content" || authority.isNullOrEmpty() || uri.userInfo != null ||
            authority in setOf(context.packageName + ".hdrmerge", context.packageName + ".focusstack",
                context.packageName + ".panoramastitch") ||
            NativeWorkFiles(context).derivativeSha(uri) != null) {
            throw IOException("This source uses a separate managed project that this package cannot carry.")
        }
    }

    private fun photos(project: ProStore.SavedProject): List<ProLayer> =
        (project.document.layers + project.resetDocument.layers).filter { it.kind == ProLayerKind.IMAGE }

    private fun artworkIds(context: Context, project: ProStore.SavedProject): List<String> {
        val artwork = (project.document.layers + project.resetDocument.layers)
            .flatMap { it.edits.creative.stickers }
        if (artwork.isEmpty()) return emptyList()
        val custom = sortedSetOf<String>()
        val library = RegularStickerLibrary.load(context)
        for (sticker in artwork) {
            val id = sticker.artwork
            val sha = sticker.artworkSha256
            when (id.pack) {
                RegularStickerLibrary.PACK_ID -> if (library.entry(id)?.sha256 != sha) throw missingArtwork()
                RegularCustomStickerStore.PACK_ID -> {
                    if (id.artwork != sha || !NativeWorkFiles.validSha(sha)) throw missingArtwork()
                    custom.add(sha)
                    if (custom.size > MAX_ARTWORK) throw assetLimit()
                }
                else -> throw missingArtwork()
            }
        }
        return custom.toList()
    }

    private fun validateSize(size: ProPixelSize) {
        if (size.edge > MAX_SOURCE_EDGE || size.pixelCount > MAX_SOURCE_PIXELS ||
            !ProMath.validSourceAspect(size.aspect)) {
            throw IOException("A Pro package original exceeds the supported photo dimensions.")
        }
    }

    private fun validatePhoto(layer: ProLayer, source: ProMaskSourceRef) {
        validateSize(source.size)
        if (layer.sourceSize?.let { it != source.size } == true ||
            layer.declaredPhotoSources().any { it != source } ||
            layer.originalIdentity?.let { it != source } == true) {
            throw IOException("An original photo no longer matches its editable Pro layer.")
        }
    }

    private fun remap(project: ProStore.SavedProject, relocate: (String) -> String): ProStore.SavedProject {
        fun document(value: ProDocument) = value.copy(layers = value.layers.map { layer ->
            if (layer.kind == ProLayerKind.IMAGE) layer.copy(uri = relocate(layer.uri)) else layer
        })
        return ProStore.SavedProject(document(project.document), document(project.resetDocument))
    }

    private fun digestSlot(uri: String): String {
        val digest = uri.removePrefix(SLOT_PREFIX)
        if (!NativeWorkFiles.validSha(digest) || uri != SLOT_PREFIX + digest) {
            throw IOException("The Pro package contains an invalid original photo slot.")
        }
        return digest
    }

    private fun readCount(input: DataInputStream, max: Int): Int = input.readInt().also {
        if (it !in 0..max) throw assetLimit()
    }

    private fun writeEntry(input: InputStream, file: File, size: Long, digest: String, checkActive: () -> Unit) {
        FileOutputStream(file).use { output ->
            transfer(input, output, size, digest, checkActive)
            output.fd.sync()
        }
    }

    private fun transfer(
        input: InputStream, output: OutputStream?, size: Long, sha256: String, checkActive: () -> Unit
    ) {
        val buffer = ByteArray(65_536)
        val digest = MessageDigest.getInstance("SHA-256")
        var remaining = size
        while (remaining > 0) {
            checkActive()
            val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (count <= 0) throw IOException("A Pro package asset is incomplete.")
            digest.update(buffer, 0, count)
            output?.write(buffer, 0, count)
            remaining -= count
        }
        if (digest.digest().hex() != sha256) throw IOException("A Pro package asset failed its checksum.")
    }

    private fun requireEnd(input: InputStream, checkActive: () -> Unit) {
        checkActive()
        if (input.read() != -1) throw IOException("The Pro package contains unexpected extra data.")
    }

    private fun DataInputStream.readExactly(count: Int) = ByteArray(count).also(::readFully)

    private fun DataOutputStream.writeDigest(sha256: String) {
        require(NativeWorkFiles.validSha(sha256))
        write(ByteArray(32) { index -> sha256.substring(index * 2, index * 2 + 2).toInt(16).toByte() })
    }

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun ByteArray.hex(): String = joinToString("") {
        val value = it.toInt() and 255
        "0123456789abcdef"[value ushr 4].toString() + "0123456789abcdef"[value and 15]
    }

    private fun assetLimit() = IOException("Pro packages support up to 112 MiB of unique original photos and artwork.")
    private fun missingArtwork() = IOException("An exact sticker asset is unavailable for this Pro project.")
}
