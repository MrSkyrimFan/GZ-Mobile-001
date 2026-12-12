package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID

internal object RegularPortablePhotoFile {
    const val MIME = "application/vnd.gzeditor.regular-photo-package"
    private val magic = "GZREGULAR-PHOTO-1\n".toByteArray(Charsets.US_ASCII)
    private val artworkMagic = "GZREGULAR-PHOTO-2\n".toByteArray(Charsets.US_ASCII)
    private val linkedMagic = "GZREGULAR-PHOTO-3\n".toByteArray(Charsets.US_ASCII)
    private val linkedManagedMagic = "GZREGULAR-PHOTO-7\n".toByteArray(Charsets.US_ASCII)
    private enum class ManagedPhoto(
        val version: Int, val format: RegularPrecisionFormat, val wireName: String, val label: String,
        val maxOriginals: Int, val maxOriginalBytes: Long
    ) {
        HDR(4, RegularPrecisionFormat.HDR_FLOAT, "hdr", "HDR bracket",
            RegularHdrSource.MAX_INPUTS, RegularHdrSource.MAX_TOTAL_INPUT_BYTES),
        FOCUS(5, RegularPrecisionFormat.FOCUS_FLOAT, "focus", "focus stack",
            RegularFocusSource.MAX_INPUTS, RegularFocusSource.MAX_TOTAL_INPUT_BYTES),
        PANORAMA(6, RegularPrecisionFormat.PANORAMA_FLOAT, "panorama", "panorama",
            RegularPanoramaSource.MAX_INPUTS, RegularPanoramaSource.MAX_INPUT_BYTES);

        val magic = ("GZREGULAR-PHOTO-$version\n").toByteArray(Charsets.US_ASCII)
        val stageName = "portable.$wireName"
        val originalSuffix = ".$wireName-input"
    }

    private data class ManagedOriginal(
        val uri: String, val identity: RegularPrecisionSource.Identity,
        val format: RegularPrecisionFormat = RegularPrecisionFormat.PNG16
    )
    private const val MAX_ORIGINAL_BYTES = 56L * 1024 * 1024
    private const val MAX_TOTAL_MEDIA_BYTES = 112L * 1024 * 1024
    private const val MAX_ARTWORKS = 82 * StickerOverlay.LIMIT
    private const val MAX_PACKAGE_BYTES =
        MAX_TOTAL_MEDIA_BYTES + RegularPortablePhotoRecipe.MAX_BYTES + MAX_ARTWORKS * 72L + 256
    private const val VAULT_LIMIT = 512L * 1024 * 1024
    private const val STORAGE_RESERVE = 72L * 1024 * 1024
    private const val FOLDER = "regular-package-sources-v1"
    private const val NAME = "original.photo"
    private const val PROOF = "original.sha256"
    private const val URI_ROOT = "regular-package-sources"
    private const val MANAGED_FORMAT = "managed.format"
    private const val READY_ARTWORK = "artwork.ready"
    private const val ACCEPTED_ARTWORK = "artwork.accepted"
    private val lock = Any()
    private val reservations = mutableMapOf<File, Long>()
    private val publishingArtwork = mutableSetOf<File>()

    data class Fingerprint(val sha: String, val bytes: Long) {
        init { require(NativeWorkFiles.validSha(sha) && bytes in 1L..MAX_ORIGINAL_BYTES) }
    }

    data class LinkedOriginal(
        val recipeSha: String,
        val original: Fingerprint,
        val artwork: Map<String, Long>
    )

    data class LinkedManagedOriginals(
        val recipeSha: String, val format: RegularPrecisionFormat, val master: Fingerprint, val originals: List<Fingerprint>
    )

    private data class ManagedRelink(val media: List<Uri>, val expected: LinkedManagedOriginals)

    class LinkedManagedOriginalsRequired(val link: LinkedManagedOriginals) :
        IOException("Choose every exact original used by this photo package.")

    class LinkedManagedOriginalsMismatch : IOException("The selected files do not match every exact original in this package.")

    class LinkedOriginalRequired(val link: LinkedOriginal) : IOException("Choose this photo package's exact original.")
    class LinkedOriginalMismatch : IOException("That file does not match this photo package's original.")
    class LinkedPackageChanged : IOException("The photo package changed. Open it again.")
    class LinkedPackageUnavailable(cause: Throwable? = null) :
        IOException("The linked photo package is unavailable. Open the package again from Photo packages.", cause)

    class Export internal constructor(
        private val file: File, private val sha: String, private val sources: List<Uri>
    ) : Closeable {
        fun write(context: Context, uri: Uri, checkActive: () -> Unit) {
            val privateProvider = context.packageName + ".nativework"
            if (uri.authority?.substringAfterLast('@').equals(privateProvider, ignoreCase = true)) {
                throw IOException("Choose a destination outside the app's private files.")
            }
            VerifiedNewDocument.writeBounded(context, uri, "photo package", file.length(), sha,
                file::inputStream, checkActive, MAX_PACKAGE_BYTES, sources)
        }

        override fun close() { file.delete() }
    }

    class Imported internal constructor(
        val recipe: RegularPortablePhotoRecipe,
        val uri: Uri,
        val precision: RegularPrecisionSource.Identity?,
        val original: Fingerprint,
        private val directory: File,
        private val artwork: Set<String>
    ) : Closeable {
        private var installing = false
        private var adopted = false
        private var closed = false

        fun beginInstallation(): Boolean = synchronized(lock) {
            if (closed || adopted || installing) return@synchronized false
            installing = true
            true
        }

        fun previewStickers(context: Context): RegularStickerBitmaps? {
            if (artwork.isEmpty()) return null
            val installed = regularStickerBitmaps(context)
            val stickers = RegularCustomStickerStore(context)
            return RegularStickerBitmaps { layer, checkActive ->
                if (layer.artwork.pack != RegularCustomStickerStore.PACK_ID) {
                    installed.verifyAndRead(layer, checkActive)
                } else {
                    val digest = layer.artworkSha256
                    if (digest !in artwork) throw NativeWorkUnavailable()
                    stickers.previewPackagedBitmap(artworkFile(directory, digest), digest, checkActive)
                }
            }
        }

        fun prepareAdoption() = synchronized(lock) {
            if (artwork.isEmpty()) return@synchronized
            if (directory !in publishingArtwork) throw NativeWorkUnavailable()
            val marker = File(directory, READY_ARTWORK)
            if (!marker.createNewFile()) throw NativeWorkUnavailable()
            try {
                FileOutputStream(marker).use { it.fd.sync() }
                NativeWorkFiles.syncDirectory(directory)
            } catch (failure: Throwable) {
                marker.delete()
                throw failure
            }
        }

        fun adopted() = synchronized(lock) {
            // The durable workspace owns these files even if the optional marker
            // update needs to finish when it next restores the original.
            adopted = true
            try {
                if (artwork.isNotEmpty()) acceptArtwork(directory)
            } catch (_: IOException) {
            } catch (_: SecurityException) {
            } catch (_: android.system.ErrnoException) {
            } finally {
                publishingArtwork.remove(directory)
            }
        }

        fun finishInstallation() = synchronized(lock) {
            installing = false
            close()
        }

        override fun close() = synchronized(lock) {
            if (!installing && !closed) {
                closed = true
                publishingArtwork.remove(directory)
                if (!adopted) remove(directory)
            }
        }
    }

    fun create(
        context: Context, source: Uri, recipe: RegularPortablePhotoRecipe,
        expectedOriginal: Fingerprint, withOriginal: Boolean = true, checkActive: () -> Unit
    ): Export {
        require(source.scheme == "content")
        val managed = ManagedPhoto.entries.firstOrNull { it.format == recipe.precisionFormat }
        if (managed != null) {
            return createManaged(context, source, recipe, expectedOriginal, managed, withOriginal, checkActive)
        }
        val assigned = recipe.precisionProof(expectedOriginal.sha, expectedOriginal.bytes)
            ?.takeIf { it.assignedSourceProfile != null }
        val cache = context.cacheDir
        recipe.validateBundledArtwork(context, checkActive)
        val recipeBytes = recipe.encode(checkActive)
        val store = RegularCustomStickerStore(context)
        val art = recipe.customArtworkIds().associateWith { store.portable(it, checkActive) }
        val artworkBytes = art.values.sumOf { it.length }
        if (art.size > MAX_ARTWORKS || expectedOriginal.bytes + artworkBytes > MAX_TOTAL_MEDIA_BYTES) throw NativeWorkLimit()
        val requiredSpace = (if (withOriginal) 2 * expectedOriginal.bytes else 0L) +
            artworkBytes + recipeBytes.size + art.size * 72L + 256
        if (cache.usableSpace - STORAGE_RESERVE < requiredSpace) {
            throw IOException("Not enough free space to prepare this photo package.")
        }
        val captured = if (withOriginal) File.createTempFile("regular-original-", ".part", cache) else null
        var archive: File? = null
        try {
            val exact = requireNotNull(context.contentResolver.openInputStream(source)).use { input ->
                when {
                    captured != null -> captured.outputStream().buffered(65_536).use { output ->
                        capture(input, output, expectedOriginal.bytes, checkActive)
                    }
                    assigned != null -> {
                        verifyAssignedSource(input, requireNotNull(recipe.precisionFormat), assigned, checkActive)
                        expectedOriginal
                    }
                    else -> capture(input, null, expectedOriginal.bytes, checkActive)
                }
            }
            if (exact != expectedOriginal) {
                throw IOException("The original changed after opening. Reopen the intended photo to create its package.")
            }
            if (assigned != null && captured != null) {
                captured.inputStream().use {
                    verifyAssignedSource(it, requireNotNull(recipe.precisionFormat), assigned, checkActive)
                }
            }
            val path = File.createTempFile("regular-package-", ".part", cache).also { archive = it }
            val hash = MessageDigest.getInstance("SHA-256")
            FileOutputStream(path).use { raw ->
                val out = DataOutputStream(DigestOutputStream(raw, hash).buffered(65_536))
                out.write(when {
                    !withOriginal -> linkedMagic
                    art.isEmpty() -> magic
                    else -> artworkMagic
                })
                out.writeInt(recipeBytes.size)
                out.write(NativeWorkFiles.digest(recipeBytes).toByteArray(Charsets.US_ASCII))
                out.write(recipeBytes)
                out.writeLong(exact.bytes)
                out.write(exact.sha.toByteArray(Charsets.US_ASCII))
                if (!withOriginal || art.isNotEmpty()) {
                    out.writeInt(art.size)
                    for ((sha, entry) in art) {
                        out.write(sha.toByteArray(Charsets.US_ASCII))
                        out.writeLong(entry.length)
                    }
                }
                captured?.inputStream()?.use { input ->
                    if (copyExact(input, out, exact.bytes, checkActive) != exact.sha || input.read() != -1) {
                        throw IOException("The captured original changed before packaging.")
                    }
                }
                for ((sha, entry) in art) {
                    entry.source().use { input ->
                        if (copyExact(input, out, entry.length, checkActive) != sha || input.read() != -1) {
                            throw IOException("A custom sticker changed before the photo package was written.")
                        }
                    }
                }
                out.flush()
                raw.fd.sync()
            }
            checkActive()
            return Export(path, hash.digest().hex(), listOf(source)).also { archive = null }
        } finally {
            captured?.delete()
            archive?.delete()
        }
    }

    fun open(context: Context, source: Uri, checkActive: () -> Unit): Imported =
        open(context, source, RegularBundledTypeface::verify, checkActive)

    internal fun open(
        context: Context, source: Uri, verifyTypeface: (TextFont, Boolean, Boolean) -> Unit, checkActive: () -> Unit
    ): Imported {
        require(source.scheme == "content")
        return requireNotNull(context.contentResolver.openInputStream(source)).use { stream ->
            read(context, stream, null, null, null, checkActive, verifyTypeface)
        }
    }

    fun open(context: Context, stream: InputStream, checkActive: () -> Unit): Imported =
        read(context, stream, null, null, null, checkActive)

    fun openLinked(
        context: Context, packageUri: Uri, originalUri: Uri, expectedLink: LinkedOriginal, checkActive: () -> Unit
    ): Imported {
        require(packageUri.scheme == "content" && originalUri.scheme == "content")
        return openLinkedArchive(context, packageUri).use { stream ->
            read(context, stream, originalUri, expectedLink, null, checkActive)
        }
    }

    fun openLinkedManaged(
        context: Context, packageUri: Uri, originals: List<Uri>, expected: LinkedManagedOriginals,
        checkActive: () -> Unit
    ): Imported {
        require(packageUri.scheme == "content")
        if (originals.size != expected.originals.size || originals.distinct().size != originals.size ||
            originals.any { it.scheme != "content" }) throw LinkedManagedOriginalsMismatch()
        return openLinkedArchive(context, packageUri).use { stream ->
            read(context, stream, null, null, ManagedRelink(originals, expected), checkActive)
        }
    }

    private fun openLinkedArchive(context: Context, packageUri: Uri): InputStream = try {
        context.contentResolver.openInputStream(packageUri) ?: throw LinkedPackageUnavailable()
    } catch (missing: FileNotFoundException) {
        throw LinkedPackageUnavailable(missing)
    } catch (denied: SecurityException) {
        throw LinkedPackageUnavailable(denied)
    }

    private fun read(
        context: Context, stream: InputStream, linkedUri: Uri?, expectedLink: LinkedOriginal?,
        managedRelink: ManagedRelink?, checkActive: () -> Unit,
        verifyTypeface: (TextFont, Boolean, Boolean) -> Unit = RegularBundledTypeface::verify
    ): Imported {
        val input = DataInputStream(stream.buffered(65_536))
        checkActive()
        val header = input.readBytesExactly(magic.size)
        val linkedManaged = header.contentEquals(linkedManagedMagic)
        if ((managedRelink != null && !linkedManaged) || (expectedLink != null && linkedManaged)) {
            throw LinkedPackageChanged()
        }
        val managed = if (linkedManaged) {
            val version = input.readUnsignedByte()
            ManagedPhoto.entries.firstOrNull { it.version == version } ?: throw NativeWorkUnavailable()
        } else {
            ManagedPhoto.entries.firstOrNull { header.contentEquals(it.magic) }
        }
        if (managed != null) {
            if (expectedLink != null) throw LinkedPackageChanged()
            return readManaged(context, input, managed, linkedManaged, managedRelink, checkActive, verifyTypeface)
        }
        val linked = header.contentEquals(linkedMagic)
        val containsArtwork = header.contentEquals(artworkMagic)
        if (!linked && !containsArtwork && !header.contentEquals(magic)) {
            throw IOException("This is not a supported Regular photo package.")
        }
        if (!linked && expectedLink != null) throw LinkedPackageChanged()
        val (recipe, recipeHash) = readRecipe(input, checkActive)
        if (ManagedPhoto.entries.any { it.format == recipe.precisionFormat }) throw NativeWorkUnavailable()
        recipe.validateBundledArtwork(context, checkActive)
        val bytes = input.readLong()
        if (bytes !in 1L..MAX_ORIGINAL_BYTES) throw IOException("The original exceeds the photo package byte budget.")
        val expected = input.readSha()
        val proof = recipe.precisionProof(expected, bytes)
        val artworkIds = recipe.customArtworkIds()
        val artwork = linkedMapOf<String, Long>()
        if (containsArtwork || linked) {
            val artworkCount = input.readInt()
            if (artworkCount !in 0..MAX_ARTWORKS || artworkCount != artworkIds.size ||
                containsArtwork && artworkCount == 0) throw NativeWorkUnavailable()
            for (id in artworkIds) {
                checkActive()
                if (input.readSha() != id) throw NativeWorkUnavailable()
                val size = input.readLong()
                if (size !in 1L..RegularCustomStickerStore.MAX_ENCODED) throw NativeWorkUnavailable()
                artwork[id] = size
            }
        } else if (artworkIds.isNotEmpty()) throw NativeWorkUnavailable()
        val mediaBytes = bytes + artwork.values.sum()
        if (mediaBytes > MAX_TOTAL_MEDIA_BYTES) throw NativeWorkLimit()
        val link = if (linked) LinkedOriginal(recipeHash, Fingerprint(expected, bytes), artwork.toMap()) else null
        if (link != null && linkedUri != null && link != expectedLink) throw LinkedPackageChanged()
        recipe.verifyBundledFonts(verifyTypeface, checkActive)
        if (link != null && linkedUri == null) throw LinkedOriginalRequired(link)
        val app = context.applicationContext
        val root = File(app.filesDir, FOLDER)
        val staging = reserve(root, mediaBytes, checkActive)
        var final: File? = null
        try {
            val stagedOriginal = File(staging, NAME)
            FileOutputStream(stagedOriginal).use { raw ->
                val output = raw.buffered(65_536)
                if (linkedUri == null) {
                    if (copyExact(input, output, bytes, checkActive) != expected) {
                        throw IOException("The package original checksum changed.")
                    }
                } else {
                    val exact = context.contentResolver.openInputStream(linkedUri)?.use { original ->
                        capture(original, output, bytes, checkActive)
                    }
                    if (exact != Fingerprint(expected, bytes)) throw LinkedOriginalMismatch()
                }
                output.flush()
                raw.fd.sync()
            }
            if (proof?.assignedSourceProfile != null) {
                stagedOriginal.inputStream().use {
                    verifyAssignedSource(it, requireNotNull(recipe.precisionFormat), proof, checkActive)
                }
            }
            val stickerStore = RegularCustomStickerStore(app)
            for ((id, countBytes) in artwork) {
                checkActive()
                val destination = artworkFile(staging, id)
                FileOutputStream(destination).use { raw ->
                    val output = raw.buffered(65_536)
                    if (copyExact(input, output, countBytes, checkActive) != id) {
                        throw IOException("A packaged sticker checksum changed.")
                    }
                    output.flush()
                    raw.fd.sync()
                }
                stickerStore.validatePackaged(destination, id, countBytes, checkActive)
            }
            if (input.read() != -1) throw IOException("The package contains unexpected trailing bytes.")
            FileOutputStream(File(staging, PROOF)).use { metadata ->
                metadata.write((expected + "\n" + bytes + "\n" + recipe.width + "\n" + recipe.height + "\n")
                    .toByteArray(Charsets.US_ASCII))
                metadata.fd.sync()
            }
            NativeWorkFiles.syncDirectory(staging)
            checkActive()
            val output = synchronized(lock) {
                val target = File(root, UUID.randomUUID().toString())
                if (target.exists()) throw IOException("A new photo package could not be allocated.")
                Files.move(staging.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                reservations.remove(staging)
                if (artwork.isNotEmpty()) publishingArtwork.add(target)
                target
            }.also { final = it }
            NativeWorkFiles.syncDirectory(root)
            val original = File(output, NAME)
            val uri = FileProvider.getUriForFile(app, app.packageName + ".nativework", original)
            checkActive()
            return Imported(recipe, uri, proof, Fingerprint(expected, bytes), output, artwork.keys.toSet()).also { final = null }
        } finally {
            synchronized(lock) {
                reservations.remove(staging)
                remove(staging)
                final?.let { unpublished ->
                    publishingArtwork.remove(unpublished)
                    remove(unpublished)
                }
            }
        }
    }

    private fun verifyAssignedSource(
        source: InputStream, format: RegularPrecisionFormat, proof: RegularPrecisionSource.Identity, checkActive: () -> Unit
    ) {
        RegularDevelopSource.open(source, format, proof, checkActive)
    }

    private fun readRecipe(
        input: DataInputStream, checkActive: () -> Unit
    ): Pair<RegularPortablePhotoRecipe, String> {
        val size = input.readInt()
        if (size !in 1..RegularPortablePhotoRecipe.MAX_BYTES) throw NativeWorkLimit()
        val sha = input.readSha()
        val bytes = ByteArray(size)
        var offset = 0
        while (offset < size) {
            checkActive()
            val count = minOf(65_536, size - offset)
            input.readFully(bytes, offset, count)
            offset += count
        }
        if (NativeWorkFiles.digest(bytes) != sha) throw IOException("The photo recipe checksum changed.")
        return RegularPortablePhotoRecipe.decode(bytes, checkActive) to sha
    }

    private fun createManaged(
        context: Context, source: Uri, recipe: RegularPortablePhotoRecipe, expected: Fingerprint,
        managed: ManagedPhoto, withOriginal: Boolean, checkActive: () -> Unit
    ): Export {
        requireManagedRecipe(recipe, managed)
        recipe.validateBundledArtwork(context, checkActive)
        val proof = requireNotNull(recipe.precisionProof(expected.sha, expected.bytes))
        val master = requireNotNull(context.contentResolver.openInputStream(source)).use {
            RegularDevelopSource.open(it, managed.format, proof, checkActive)
        }
        val bracket = managedOriginals(master)
        val recipeBytes = recipe.encode(checkActive)
        val mediaBytes = expected.bytes + bracket.sumOf { it.identity.byteLength }
        val cache = context.cacheDir
        val archiveSpace = if (withOriginal) mediaBytes else expected.bytes
        if (mediaBytes > MAX_TOTAL_MEDIA_BYTES || cache.usableSpace - STORAGE_RESERVE <
            archiveSpace + expected.bytes + recipeBytes.size + 32_768L) throw NativeWorkLimit()

        val portable = File.createTempFile("regular-master-location-", ".part", cache)
        var archive: File? = null
        try {
            val portableProof = writeManagedCopy(portable, master,
                bracket.indices.map { portableInput(managed, it) }, checkActive)
            val path = File.createTempFile("regular-photo-master-", ".part", cache).also { archive = it }
            val hash = MessageDigest.getInstance("SHA-256")
            FileOutputStream(path).use { raw ->
                val out = DataOutputStream(DigestOutputStream(raw, hash).buffered(65_536))
                out.write(if (withOriginal) managed.magic else linkedManagedMagic)
                if (!withOriginal) out.writeByte(managed.version)
                out.writeInt(recipeBytes.size)
                out.write(NativeWorkFiles.digest(recipeBytes).toByteArray(Charsets.US_ASCII))
                out.write(recipeBytes)
                out.writeLong(portableProof.bytes)
                out.write(portableProof.sha.toByteArray(Charsets.US_ASCII))
                out.writeByte(bracket.size)
                for (input in bracket) {
                    out.writeLong(input.identity.byteLength)
                    out.write(input.identity.sha256.toByteArray(Charsets.US_ASCII))
                }
                portable.inputStream().use { file ->
                    if (copyExact(file, out, portableProof.bytes, checkActive) != portableProof.sha || file.read() != -1) {
                        throw NativeWorkUnavailable()
                    }
                }
                for (input in bracket) {
                    val uri = Uri.parse(input.uri)
                    requireNotNull(context.contentResolver.openInputStream(uri)).use { original ->
                        val bytes = input.identity.byteLength
                        val sha = input.identity.sha256
                        val matches = if (withOriginal) {
                            copyExact(original, out, bytes, checkActive) == sha && original.read() == -1
                        } else {
                            capture(original, null, bytes, checkActive) == Fingerprint(sha, bytes)
                        }
                        if (!matches) throw IOException("An original in this ${managed.label} changed. Open the exact inputs again.")
                    }
                }
                checkActive()
                out.flush()
                raw.fd.sync()
            }
            val protectedSources = listOf(source) + bracket.map { Uri.parse(it.uri) }
            checkActive()
            return Export(path, hash.digest().hex(), protectedSources).also { archive = null }
        } finally {
            portable.delete()
            archive?.delete()
        }
    }

    private fun readManaged(
        context: Context, input: DataInputStream, managed: ManagedPhoto, linked: Boolean,
        relink: ManagedRelink?, checkActive: () -> Unit, verifyTypeface: (TextFont, Boolean, Boolean) -> Unit
    ): Imported {
        val (recipe, recipeSha) = readRecipe(input, checkActive)
        requireManagedRecipe(recipe, managed)
        recipe.validateBundledArtwork(context, checkActive)
        val bodyBytes = input.readLong()
        val portableProof = Fingerprint(input.readSha(), bodyBytes)
        val sources = input.readUnsignedByte()
        if (sources !in 2..managed.maxOriginals) throw NativeWorkUnavailable()
        val originals = List(sources) {
            val originalBytes = input.readLong()
            Fingerprint(input.readSha(), originalBytes)
        }
        val originalsBytes = originals.sumOf(Fingerprint::bytes)
        if (originals.map(Fingerprint::sha).distinct().size != originals.size ||
            originalsBytes > managed.maxOriginalBytes ||
            originalsBytes + portableProof.bytes > MAX_TOTAL_MEDIA_BYTES) throw NativeWorkLimit()
        val link = if (linked) LinkedManagedOriginals(recipeSha, managed.format, portableProof, originals) else null
        if (link != null && relink != null && relink.expected != link) throw LinkedPackageChanged()
        recipe.verifyBundledFonts(verifyTypeface, checkActive)
        if (link != null && relink == null) throw LinkedManagedOriginalsRequired(link)

        val app = context.applicationContext
        val root = File(app.filesDir, FOLDER)
        val staging = reserve(root, originalsBytes + 2 * portableProof.bytes + 32_768L, checkActive)
        var final: File? = null
        try {
            val portable = File(staging, managed.stageName)
            writeIncoming(input, portable, portableProof, checkActive)
            val identity = requireNotNull(recipe.precisionProof(portableProof.sha, portableProof.bytes))
            val master = portable.inputStream().use { RegularDevelopSource.open(it, managed.format, identity, checkActive) }
            val refs = managedOriginals(master)
            if (refs.map { Fingerprint(it.identity.sha256, it.identity.byteLength) } != originals ||
                refs.map { it.uri } != originals.indices.map { portableInput(managed, it) }) throw NativeWorkUnavailable()
            val target = File(root, UUID.randomUUID().toString())
            val nativeAuthority = app.packageName + ".nativework"
            if (relink != null) retainLinkedOriginals(app, staging, relink.media, originals, managed, checkActive)
            val locations = originals.mapIndexed { index, original ->
                val name = original.sha + managed.originalSuffix
                val file = File(staging, name)
                if (!linked) writeIncoming(input, file, original, checkActive)
                val source = file.inputStream().use { candidate ->
                    when (managed) {
                        ManagedPhoto.HDR -> RegularHdrDevelop.openBracket(candidate, original.bytes, checkActive)
                        ManagedPhoto.FOCUS -> RegularFocusDevelop.openSlice(candidate, original.bytes, checkActive)
                        ManagedPhoto.PANORAMA -> RegularPanoramaDevelop.openShot(candidate, original.bytes, checkActive)
                    }
                }
                val recorded = refs[index]
                val matches = when (master) {
                    is RegularHdrSource -> master.recipe.inputs[index].matches(source)
                    is RegularFocusSource -> master.recipe.inputs[index].matches(source)
                    is RegularPanoramaSource -> master.recipe.inputs[index].matches(source)
                    else -> source.identity == recorded.identity && source.format == recorded.format
                }
                if (!matches) throw NativeWorkUnavailable()
                FileProvider.getUriForFile(app, nativeAuthority, File(target, name)).toString()
            }
            checkActive()
            if (input.read() != -1) throw IOException("The photo package contains unexpected trailing bytes.")
            val rebound = writeManagedCopy(File(staging, NAME), master, locations, checkActive)
            if (!portable.delete()) throw NativeWorkUnavailable()
            val reboundIdentity = requireNotNull(recipe.precisionProof(rebound.sha, rebound.bytes))
            FileOutputStream(File(staging, MANAGED_FORMAT)).use { marker ->
                marker.write((managed.format.name + "\n").toByteArray(Charsets.US_ASCII))
                marker.fd.sync()
            }
            FileOutputStream(File(staging, PROOF)).use { marker ->
                marker.write(("${rebound.sha}\n${rebound.bytes}\n${recipe.width}\n${recipe.height}\n")
                    .toByteArray(Charsets.US_ASCII))
                marker.fd.sync()
            }
            NativeWorkFiles.syncDirectory(staging)
            checkActive()
            synchronized(lock) {
                if (target.exists()) throw NativeWorkUnavailable()
                Files.move(staging.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                reservations.remove(staging)
            }
            final = target
            NativeWorkFiles.syncDirectory(root)
            val uri = FileProvider.getUriForFile(app, nativeAuthority, File(target, NAME))
            checkActive()
            return Imported(recipe, uri, reboundIdentity, rebound, target, emptySet()).also { final = null }
        } finally {
            synchronized(lock) {
                reservations.remove(staging)
                remove(staging)
                final?.let(::remove)
            }
        }
    }

    private fun retainLinkedOriginals(
        context: Context, staging: File, selected: List<Uri>, originals: List<Fingerprint>, managed: ManagedPhoto,
        checkActive: () -> Unit
    ) {
        val remaining = originals.toMutableSet()
        val scratch = File(staging, "source-relink.part")
        for (uri in selected) {
            checkActive()
            val maximum = remaining.maxOf(Fingerprint::bytes)
            val exact = requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                FileOutputStream(scratch).use { raw ->
                    val buffered = raw.buffered(65_536)
                    val proof = capture(input, buffered, maximum, checkActive)
                    buffered.flush()
                    raw.fd.sync()
                    proof
                }
            }
            if (!remaining.remove(exact)) throw LinkedManagedOriginalsMismatch()
            Files.move(scratch.toPath(), File(staging, exact.sha + managed.originalSuffix).toPath(),
                StandardCopyOption.ATOMIC_MOVE)
        }
        if (remaining.isNotEmpty()) throw LinkedManagedOriginalsMismatch()
    }

    private fun writeIncoming(input: InputStream, target: File, expected: Fingerprint, checkActive: () -> Unit) {
        FileOutputStream(target).use { raw ->
            val output = raw.buffered(65_536)
            if (copyExact(input, output, expected.bytes, checkActive) != expected.sha) {
                throw IOException("A photo package component failed its checksum.")
            }
            output.flush()
            raw.fd.sync()
        }
    }

    private fun writeManagedCopy(
        target: File, master: RegularDevelopSource, locations: List<String>, checkActive: () -> Unit
    ): Fingerprint {
        val hash = MessageDigest.getInstance("SHA-256")
        FileOutputStream(target).use { raw ->
            val output = DigestOutputStream(raw, hash).buffered(65_536)
            when (master) {
                is RegularHdrSource -> master.writeWithOriginalLocations(output, locations, checkActive)
                is RegularFocusSource -> master.writeWithOriginalLocations(output, locations, checkActive)
                is RegularPanoramaSource -> master.writeWithOriginalLocations(output, locations, checkActive)
                else -> throw NativeWorkUnavailable()
            }
            raw.fd.sync()
        }
        return Fingerprint(hash.digest().hex(), target.length())
    }

    private fun managedOriginals(master: RegularDevelopSource): List<ManagedOriginal> = when (master) {
        is RegularHdrSource -> master.recipe.inputs.map { ManagedOriginal(it.uri, it.identity, it.format) }
        is RegularFocusSource -> master.recipe.inputs.map { ManagedOriginal(it.uri, it.identity, it.format) }
        is RegularPanoramaSource -> master.recipe.inputs.map { ManagedOriginal(it.uri, it.identity, it.format) }
        else -> throw NativeWorkUnavailable()
    }

    private fun requireManagedRecipe(recipe: RegularPortablePhotoRecipe, managed: ManagedPhoto) {
        if (recipe.precisionFormat != managed.format || recipe.customArtworkIds().isNotEmpty()) {
            throw NativeWorkUnavailable()
        }
    }

    private fun portableInput(managed: ManagedPhoto, index: Int): String =
        "content://gz-photo-package/${managed.wireName}/$index"

    fun retainedRasterProof(context: Context, uri: Uri): ProMaskSourceRef? {
        val segments = uri.pathSegments
        if (uri.authority != context.packageName + ".nativework" || segments.firstOrNull() != URI_ROOT) return null
        val id = segments.getOrNull(1) ?: throw NativeWorkUnavailable()
        if (uri.scheme != "content" || segments.size != 3 || uri.encodedPath != "/$URI_ROOT/$id/$NAME" ||
            uri.query != null || uri.fragment != null || UUID.fromString(id).toString() != id) throw NativeWorkUnavailable()
        val root = File(context.applicationContext.filesDir, FOLDER)
        val directory = File(root, id)
        val marker = File(directory, PROOF)
        val image = File(directory, NAME)
        if (!Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            !Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            !NativeWorkFiles.regular(marker) || marker.length() !in 71L..90L ||
            !NativeWorkFiles.regular(image)) throw NativeWorkUnavailable()
        val lines = marker.readLines(Charsets.US_ASCII)
        if (lines.size != 4) throw NativeWorkUnavailable()
        val bytes = lines[1].toLongOrNull()?.takeIf { it.toString() == lines[1] }
            ?: throw NativeWorkUnavailable()
        if (image.length() != bytes) throw NativeWorkUnavailable()
        val width = lines[2].toIntOrNull()?.takeIf { it in 1..65_535 && it.toString() == lines[2] }
            ?: throw NativeWorkUnavailable()
        val height = lines[3].toIntOrNull()?.takeIf { it in 1..65_535 && it.toString() == lines[3] }
            ?: throw NativeWorkUnavailable()
        return ProMaskSourceRef(lines[0], bytes, ProPixelSize(width, height))
    }

    fun hasManagedSourceProof(
        context: Context, uri: Uri, identity: RegularPrecisionSource.Identity, format: RegularPrecisionFormat
    ): Boolean {
        val proof = retainedRasterProof(context, uri) ?: return false
        if (proof.sha256 != identity.sha256 || proof.bytes != identity.byteLength ||
            proof.size.width != identity.width || proof.size.height != identity.height) return false
        val id = uri.pathSegments[1]
        val marker = File(context.applicationContext.filesDir, "$FOLDER/$id/$MANAGED_FORMAT")
        val exact = (format.name + "\n").toByteArray(Charsets.US_ASCII)
        return NativeWorkFiles.regular(marker) && marker.length() == exact.size.toLong() &&
            marker.readBytes().contentEquals(exact)
    }

    /** Only call for a recovered, durable native workspace referring to its private original. */
    fun restoreAcceptedArtwork(context: Context, uri: Uri) = synchronized(lock) {
        if (retainedRasterProof(context, uri) == null) return@synchronized
        val directory = File(context.applicationContext.filesDir, "$FOLDER/${uri.pathSegments[1]}")
        if (directory !in publishingArtwork) acceptArtwork(directory)
    }

    private fun acceptArtwork(directory: File) {
        val ready = File(directory, READY_ARTWORK)
        if (!NativeWorkFiles.regular(ready) || ready.length() != 0L) return
        val accepted = File(directory, ACCEPTED_ARTWORK)
        Files.move(ready.toPath(), accepted.toPath(), StandardCopyOption.ATOMIC_MOVE)
        NativeWorkFiles.syncDirectory(directory)
    }

    fun packagedArtworkCandidates(context: Context, digest: String): List<File> = synchronized(lock) {
        if (!NativeWorkFiles.validSha(digest)) return@synchronized emptyList()
        val root = File(context.applicationContext.filesDir, FOLDER)
        if (!Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS)) return@synchronized emptyList()
        root.listFiles().orEmpty().asSequence().filter { folder ->
            folder !in publishingArtwork &&
                Files.isDirectory(folder.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                runCatching { UUID.fromString(folder.name).toString() == folder.name }.getOrDefault(false) &&
                NativeWorkFiles.regular(File(folder, ACCEPTED_ARTWORK)) && File(folder, ACCEPTED_ARTWORK).length() == 0L
        }.map { artworkFile(it, digest) }
            .filter { NativeWorkFiles.regular(it) && it.length() in 1L..RegularCustomStickerStore.MAX_ENCODED }
            .toList()
    }

    private fun artworkFile(folder: File, digest: String) = File(folder, "$digest.sticker")

    private fun reserve(root: File, bytes: Long, checkActive: () -> Unit): File = synchronized(lock) {
        checkActive()
        NativeWorkFiles.mkdir(root)
        if (!Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS)) throw NativeWorkUnavailable()
        NativeWorkFiles.syncDirectory(checkNotNull(root.parentFile))
        val existing = root.listFiles() ?: throw NativeWorkUnavailable()
        var stored = 0L
        for (folder in existing) {
            if (!Files.isDirectory(folder.toPath(), LinkOption.NOFOLLOW_LINKS)) continue
            if (folder in reservations) {
                stored += requireNotNull(reservations[folder])
            } else if (folder.name.startsWith(".pending-") &&
                folder.lastModified() < System.currentTimeMillis() - 24L * 60 * 60 * 1000) {
                remove(folder)
            } else {
                stored += folder.listFiles().orEmpty().asSequence()
                    .filter { NativeWorkFiles.regular(it) }.sumOf { it.length() }
            }
            if (stored > VAULT_LIMIT - bytes) throw NativeWorkLimit()
        }
        if (root.usableSpace - STORAGE_RESERVE < bytes) throw IOException("Not enough free space to retain the original.")
        Files.createTempDirectory(root.toPath(), ".pending-").toFile().also { reservations[it] = bytes }
    }

    private fun remove(folder: File) {
        if (!Files.isDirectory(folder.toPath(), LinkOption.NOFOLLOW_LINKS)) return
        File(folder, NAME).delete()
        File(folder, PROOF).delete()
        File(folder, MANAGED_FORMAT).delete()
        File(folder, "source-relink.part").delete()
        File(folder, READY_ARTWORK).delete()
        File(folder, ACCEPTED_ARTWORK).delete()
        ManagedPhoto.entries.forEach { File(folder, it.stageName).delete() }
        folder.listFiles().orEmpty().filter {
            NativeWorkFiles.validSha(it.name.substringBeforeLast('.')) &&
                (it.name.endsWith(".sticker") || ManagedPhoto.entries.any { kind -> it.name.endsWith(kind.originalSuffix) })
        }.forEach { it.delete() }
        folder.delete()
    }

    private fun capture(input: InputStream, output: OutputStream?, maximum: Long,
        checkActive: () -> Unit): Fingerprint {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65_536)
        var total = 0L
        while (true) {
            checkActive()
            val count = input.read(buffer)
            if (count == -1) break
            if (count == 0) throw IOException("The original failed to supply photo bytes.")
            total += count
            if (total > maximum) {
                throw IOException("The original changed after opening. Reopen the intended photo to create its package.")
            }
            hash.update(buffer, 0, count)
            output?.write(buffer, 0, count)
        }
        if (total == 0L) throw IOException("The original photo is empty.")
        return Fingerprint(hash.digest().hex(), total)
    }

    private fun copyExact(input: InputStream, output: OutputStream, size: Long, checkActive: () -> Unit): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65_536)
        var remaining = size
        while (remaining > 0L) {
            checkActive()
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (count <= 0) throw IOException("The photo package ended before its exact original.")
            hash.update(buffer, 0, count)
            output.write(buffer, 0, count)
            remaining -= count
        }
        return hash.digest().hex()
    }

    private fun DataInputStream.readBytesExactly(count: Int) = ByteArray(count).also(::readFully)

    private fun DataInputStream.readSha() = readBytesExactly(64).toString(Charsets.US_ASCII).also {
        require(NativeWorkFiles.validSha(it)) { "Invalid photo package checksum." }
    }

    private fun ByteArray.hex(): String = joinToString("") {
        val value = it.toInt() and 255
        "0123456789abcdef"[value ushr 4].toString() + "0123456789abcdef"[value and 15]
    }
}
