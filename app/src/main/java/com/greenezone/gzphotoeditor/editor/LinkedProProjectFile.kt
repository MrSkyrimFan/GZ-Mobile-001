package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.security.MessageDigest

/** Link-only Pro projects carry native records and verified references, with no original media payload. */
internal object LinkedProProjectFile {
    const val MIME = "application/vnd.greenezone.pro+gzprolink"
    private val grants = ProLinkGrantLeases()
    private val continuationMagic = "GZPRO-LINKED-2\n".toByteArray(Charsets.US_ASCII)
    private const val CHECKSUM_BYTES = 32
    private const val ORIGINAL_SLOT = "content://pro-embedded-source.invalid/original/"

    data class Slot(
        val source: ProMaskSourceRef,
        val currentNames: List<String>,
        val resetNames: List<String>
    ) {
        val key: String get() = source.sha256
    }

    class Plan internal constructor(
        val slots: List<Slot>,
        val selectedLayerId: String?,
        private val bind: (Map<String, String>) -> ProStore.SavedProject
    ) {
        fun resolve(context: Context, choices: Map<String, Uri>, checkActive: () -> Unit): Verified {
            if (choices.keys != slots.mapTo(mutableSetOf()) { it.key } || choices.values.toSet().size != choices.size) {
                throw IOException("Choose the matching original for every source.")
            }
            // Refresh every source before acquiring any persistent permission.
            for (slot in slots) verify(context, slot, choices.getValue(slot.key), checkActive)
            val project = bind(choices.mapValues { it.value.toString() })
            if (!ProMath.valid(project.document) || (project.resetDocument.layers.isNotEmpty() &&
                    !ProMath.valid(project.resetDocument))) {
                throw IOException("The linked originals cannot be attached to these layers.")
            }
            val acquired = mutableListOf<ProLinkGrantLeases.Lease>()
            try {
                for (uri in choices.values.distinct()) keepReadable(context, uri, checkActive)?.let(acquired::add)
                // A provider may have changed between the original selection and persistent grant.
                for (slot in slots) verify(context, slot, choices.getValue(slot.key), checkActive)
                checkActive()
                return Verified(project, selectedLayerId, acquired.toList())
            } catch (problem: Throwable) {
                acquired.forEach { it.close() }
                throw problem
            }
        }
    }

    class Verified internal constructor(
        val project: ProStore.SavedProject,
        val selectedLayerId: String?,
        private val acquired: List<ProLinkGrantLeases.Lease>
    ) : Closeable {
        fun adopted() = acquired.forEach { it.adopted() }

        override fun close() = acquired.forEach { it.close() }
    }

    fun write(
        context: Context, project: ProStore.SavedProject, selectedLayerId: String?,
        output: OutputStream, checkActive: () -> Unit
    ) = EmbeddedProProjectFile.writeLink(context, project, selectedLayerId, output, checkActive)

    fun read(context: Context, input: InputStream, checkActive: () -> Unit): Plan {
        val archive = EmbeddedProProjectFile.readLink(context, input, checkActive)
        val slots = archive.originals.map { source ->
            val (current, reset) = archive.usesOf(source)
            Slot(source, current, reset)
        }
        return Plan(slots, archive.selectedLayerId, archive::bindLinks)
    }

    sealed interface Archive {
        data class Standalone(val plan: Plan) : Archive
    }

    /** The documents name one original slot; the sender's finish references cannot be installed locally. */
    data class Continuation(
        val current: ProDocument,
        val reset: ProDocument,
        val opacityParent: ProDocument,
        val originPro: ProDocument,
        val exposure: EditDocument,
        val selectedLayerId: String?,
        val parentRef: NativeRevisionRef,
        val originProRef: NativeRevisionRef,
        val originRegularRef: NativeRevisionRef,
        val expectedDerivative: ProPrecisionPngRef,
        val expectedDerivativeHasAlpha: Boolean
    ) : Archive {
        val original: ProPrecisionPngRef get() = requireNotNull(opacityParent.layers.single().precisionPng16)

        fun originalPlan(): Plan {
            val parentLayer = opacityParent.layers.single()
            val slot = Slot(original.source, current.layers.map { it.name }, reset.layers.map { it.name })
            return Plan(listOf(slot), selectedLayerId) { choices ->
                val originalUri = Uri.parse(choices.getValue(slot.key))
                ProStore.SavedProject(
                    ProPrecisionBridge.rebindTypedPhoto(opacityParent, parentLayer, originalUri),
                    ProPrecisionBridge.rebindTypedPhoto(reset, parentLayer, originalUri)
                )
            }
        }
    }

    /** Dispatch the same linked-file route by version without binding a source or acquiring a grant. */
    fun readArchive(context: Context, input: InputStream, checkActive: () -> Unit): Archive {
        checkActive()
        val stream = PushbackInputStream(input, continuationMagic.size)
        val header = ByteArray(continuationMagic.size)
        DataInputStream(stream).readFully(header)
        if (header.contentEquals(continuationMagic)) return readContinuation(DataInputStream(stream), checkActive)
        stream.unread(header)
        return Archive.Standalone(read(context, stream, checkActive))
    }

    data class ContinuationExport(
        val state: NativeWorkState,
        val parent: ProDocument,
        val origin: ProDocument,
        val selection: String?
    ) {
        fun write(context: Context, output: OutputStream, checkActive: () -> Unit) {
            val layer = parent.layers.singleOrNull() ?: unsupportedContinuation()
            val uri = Uri.parse(layer.uri)
            val source = layer.precisionPng16?.source ?: unsupportedContinuation()
            verify(context, Slot(source, emptyList(), emptyList()), uri, checkActive)
            writeContinuation(state, parent, origin, selection, output, checkActive)
        }
    }

    /** Prepare an archive from captured sender records, including the actual pre-finish parent. */
    fun writeContinuation(
        state: NativeWorkState, opacityParent: ProDocument, originPro: ProDocument, selectedLayerId: String?,
        output: OutputStream, checkActive: () -> Unit
    ) {
        checkActive()
        val pro = state.pro ?: unsupportedContinuation()
        val regular = state.regular ?: unsupportedContinuation()
        val link = state.link ?: unsupportedContinuation()
        val derivative = link.derivative ?: unsupportedContinuation()
        val precision = derivative.precisionPng16 ?: unsupportedContinuation()
        val originProRef = link.proOrigin ?: unsupportedContinuation()
        val originRegularRef = link.regularOrigin ?: unsupportedContinuation()
        val reset = pro.reset ?: unsupportedContinuation()
        val layer = opacityParent.layers.singleOrNull() ?: unsupportedContinuation()
        val original = layer.precisionPng16 ?: unsupportedContinuation()
        val slot = ORIGINAL_SLOT + original.source.sha256
        val senderUri = Uri.parse(layer.uri)
        requireContinuation(senderUri.scheme == "content" && !senderUri.authority.isNullOrEmpty() &&
            senderUri.authority != Uri.parse(slot).authority)
        requireContinuation(state.mode == NativeWorkMode.PRO && pro.documentEstablished &&
            link.ownedPlacementId == layer.nativePlacementId && link.regularInput == derivative.size &&
            link.precisionProfile == RegularWorkingProfile.SRGB && derivative.hasAlpha &&
            derivative.sha == precision.source.sha256 && derivative.bytes == precision.source.bytes &&
            derivative.size == precision.source.size && regular.uri == derivative.uri &&
            regular.precisionFormat == RegularPrecisionFormat.PNG16 &&
            regular.precision == ProPrecisionBridge.typedIdentity(precision) && regular.reset == EditDocument())

        fun redact(document: ProDocument): ProDocument {
            val photo = document.layers.singleOrNull() ?: unsupportedContinuation()
            requireContinuation(photo.uri == layer.uri)
            return document.copy(layers = listOf(photo.copy(uri = slot)))
        }

        val plan = Continuation(
            current = redact(pro.document), reset = redact(reset), opacityParent = redact(opacityParent),
            originPro = redact(originPro), exposure = regular.document, selectedLayerId = selectedLayerId,
            parentRef = derivative.parent, originProRef = originProRef, originRegularRef = originRegularRef,
            expectedDerivative = precision, expectedDerivativeHasAlpha = derivative.hasAlpha
        )
        validateContinuation(plan)
        requireContinuation(derivative.parent == proReference(opacityParent, checkActive) &&
            originProRef == proReference(originPro, checkActive))
        val metadata = encodeContinuation(plan, checkActive)
        if (metadata.size > maxContinuationBody()) throw IOException("The linked Pro manifest exceeds its size limit.")
        checkActive()
        DataOutputStream(output).apply {
            write(continuationMagic)
            writeInt(metadata.size)
            write(hash(metadata))
            write(metadata)
            flush()
        }
        checkActive()
    }

    private fun encodeContinuation(plan: Continuation, checkActive: () -> Unit): ByteArray =
        ByteArrayOutputStream().also { buffer ->
            val body = DataOutputStream(buffer)
            body.writeUTF(plan.selectedLayerId.orEmpty())
            body.writeReference(plan.parentRef)
            body.writeReference(plan.originProRef)
            body.writeReference(plan.originRegularRef)
            with(plan.expectedDerivative.source) {
                body.writeUTF(sha256)
                body.writeLong(bytes)
                body.writeInt(size.width)
                body.writeInt(size.height)
            }
            body.writeBoolean(plan.expectedDerivativeHasAlpha)
            body.writeUTF(plan.expectedDerivative.profile.name)
            listOf(plan.current, plan.reset, plan.opacityParent, plan.originPro).forEach {
                body.writeRecord(ProStore.encode(it, checkActive).toByteArray(Charsets.UTF_8), NativeWorkFiles.MAX_PRO_BYTES)
            }
            body.writeRecord(recipeBytes(plan.exposure), NativeWorkFiles.MAX_REGULAR_BYTES)
        }.toByteArray()

    private fun readContinuation(input: DataInputStream, checkActive: () -> Unit): Continuation {
        val count = input.readInt()
        if (count !in 1..maxContinuationBody()) throw IOException("The linked Pro manifest exceeds its size limit.")
        val expected = ByteArray(CHECKSUM_BYTES).also { input.readFully(it) }
        val bytes = ByteArray(count).also { input.readFully(it) }
        checkActive()
        if (!MessageDigest.isEqual(expected, hash(bytes))) throw IOException("The linked Pro manifest is damaged.")
        if (input.read() != -1) throw IOException("Unexpected data after the linked Pro manifest.")

        val body = DataInputStream(ByteArrayInputStream(bytes))
        val selected = body.readUTF().ifEmpty { null }
        val parent = body.readReference(NativeWorkMode.PRO)
        val originPro = body.readReference(NativeWorkMode.PRO)
        val originRegular = body.readReference(NativeWorkMode.REGULAR)
        val sha = body.readUTF()
        val length = body.readLong()
        val width = body.readInt()
        val height = body.readInt()
        requireContinuation(NativeWorkFiles.validSha(sha) && length in 1..NativeWorkFiles.MAX_DERIVATIVE_BYTES &&
            width in 1..NativeWorkFiles.MAX_DERIVATIVE_EDGE && height in 1..NativeWorkFiles.MAX_DERIVATIVE_EDGE)
        val hasAlpha = body.readUnsignedByte()
        requireContinuation(hasAlpha == 1 && body.readUTF() == RegularWorkingProfile.SRGB.name)
        val derivative = ProPrecisionPngRef(ProMaskSourceRef(sha, length, ProPixelSize(width, height)),
            RegularWorkingProfile.SRGB)

        val current = body.readPro(checkActive)
        val reset = body.readPro(checkActive)
        val opacityParent = body.readPro(checkActive)
        val proOrigin = body.readPro(checkActive)
        val recipe = body.readRecord(NativeWorkFiles.MAX_REGULAR_BYTES)
        val exposure = EditDocumentCodec.decode(recipe.toString(Charsets.UTF_8)) ?: unsupportedContinuation()
        requireContinuation(body.read() == -1)
        return Continuation(current, reset, opacityParent, proOrigin, exposure, selected,
            parent, originPro, originRegular, derivative, expectedDerivativeHasAlpha = hasAlpha == 1).also {
            validateContinuation(it)
            requireContinuation(bytes.contentEquals(encodeContinuation(it, checkActive)))
            checkActive()
        }
    }

    private fun validateContinuation(plan: Continuation) {
        val parentLayer = plan.opacityParent.layers.singleOrNull() ?: unsupportedContinuation()
        val original = parentLayer.precisionPng16 ?: unsupportedContinuation()
        val size = original.source.size
        val layerId = parentLayer.layerId ?: unsupportedContinuation()
        val placementId = parentLayer.nativePlacementId ?: unsupportedContinuation()
        val slot = ORIGINAL_SLOT + original.source.sha256
        requireContinuation(original == ProPrecisionPngRef(original.source, RegularWorkingProfile.SRGB) &&
            plan.expectedDerivativeHasAlpha &&
            plan.expectedDerivative == ProPrecisionPngRef(plan.expectedDerivative.source, RegularWorkingProfile.SRGB) &&
            plan.expectedDerivative.source.size == size && size.edge <= NativeWorkFiles.MAX_DERIVATIVE_EDGE &&
            size.pixelCount <= NativeWorkFiles.MAX_DERIVATIVE_PIXELS && ProMath.validSourceAspect(size.aspect) &&
            ProMath.validId(layerId) && placementId.length in 1..80 &&
            (plan.selectedLayerId == null || plan.selectedLayerId == layerId) &&
            parentLayer.opacity in 0f..1f && parentLayer.opacity != 1f &&
            ProPrecisionBridge.supportsExposure(plan.exposure) && plan.exposure != EditDocument())

        val neutralLayer = ProImageGeometry.recordImport(
            ProLayer(slot, name = parentLayer.name, layerId = layerId, precisionPng16 = original),
            size, placementId = placementId
        )
        val base = ProDocument(listOf(neutralLayer), background = ProBackground.TRANSPARENT,
            sourceAspectRatio = size.aspect, canvasSize = size)
        val neutral = base.copy(sourceCanvasSetup = ProCanvasSetup.from(base))
        val expectedParent = neutral.copy(layers = listOf(neutralLayer.copy(opacity = parentLayer.opacity)))
        val exposureRef = reference(NativeWorkMode.REGULAR, recipeBytes(plan.exposure))
        val finish = ProLinkedFinishRef(exposureRef.sha, size, size,
            plan.parentRef.sha, plan.expectedDerivative.source.sha256)
        requireContinuation(plan.opacityParent == expectedParent && plan.current == expectedParent.copy(linkedFinishes = listOf(finish)) &&
            plan.reset == neutral && plan.originPro == neutral &&
            plan.parentRef.mode == NativeWorkMode.PRO && plan.originProRef.mode == NativeWorkMode.PRO &&
            plan.parentRef.sha != plan.originProRef.sha &&
            plan.originRegularRef == reference(NativeWorkMode.REGULAR, recipeBytes(EditDocument())))
    }

    private fun DataOutputStream.writeReference(ref: NativeRevisionRef) {
        writeUTF(ref.sha)
        writeLong(ref.bytes)
    }

    private fun DataInputStream.readReference(mode: NativeWorkMode): NativeRevisionRef {
        val sha = readUTF()
        val bytes = readLong()
        val max = if (mode == NativeWorkMode.PRO) NativeWorkFiles.MAX_PRO_BYTES else NativeWorkFiles.MAX_REGULAR_BYTES
        requireContinuation(NativeWorkFiles.validSha(sha) && bytes in 1..max)
        return NativeRevisionRef(mode, sha, bytes)
    }

    private fun DataOutputStream.writeRecord(bytes: ByteArray, max: Long) {
        requireContinuation(bytes.size.toLong() in 1..max)
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.readRecord(max: Long): ByteArray {
        val count = readInt()
        requireContinuation(count.toLong() in 1..max && count <= available())
        return ByteArray(count).also { readFully(it) }
    }

    private fun DataInputStream.readPro(checkActive: () -> Unit): ProDocument {
        checkActive()
        val bytes = readRecord(NativeWorkFiles.MAX_PRO_BYTES)
        return ProStore.decode(bytes.toString(Charsets.UTF_8)) ?: unsupportedContinuation()
    }

    private fun proReference(document: ProDocument, checkActive: () -> Unit) =
        reference(NativeWorkMode.PRO, ProStore.encode(document, checkActive).toByteArray(Charsets.UTF_8))

    private fun reference(mode: NativeWorkMode, bytes: ByteArray) =
        NativeRevisionRef(mode, NativeWorkFiles.digest(bytes), bytes.size.toLong())

    private fun recipeBytes(recipe: EditDocument) = EditDocumentCodec.encodeBounded(recipe).toByteArray(Charsets.UTF_8)

    private fun maxContinuationBody() = EmbeddedProProjectFile.MAX_LINKED_BYTES.toInt() -
        continuationMagic.size - Int.SIZE_BYTES - CHECKSUM_BYTES

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun requireContinuation(valid: Boolean) {
        if (!valid) unsupportedContinuation()
    }

    private fun unsupportedContinuation(): Nothing =
        throw IOException("This linked Pro file has unsupported continuation records.")

    /** Relink the exact selected binding's URI; share only aliases already bound to this same source. */
    fun mounted(project: ProStore.SavedProject, selectedId: String, expected: ProMaskSourceRef): Plan? {
        val selected = project.document.layers.getOrNull(project.document.indexOfLayerId(selectedId))
            ?.takeIf { it.originalIdentity == expected && it.kind == ProLayerKind.IMAGE } ?: return null
        fun matches(layer: ProLayer) = layer.kind == ProLayerKind.IMAGE &&
            layer.uri == selected.uri && layer.originalIdentity == expected
        val slot = Slot(expected, project.document.layers.filter(::matches).map { it.name },
            project.resetDocument.layers.filter(::matches).map { it.name })
        return Plan(listOf(slot), selectedId) { mapped ->
            val uri = mapped.getValue(slot.key)
            fun remap(document: ProDocument) = document.copy(layers = document.layers.map { layer ->
                if (matches(layer)) layer.copy(uri = uri) else layer
            })
            ProStore.SavedProject(remap(project.document), remap(project.resetDocument))
        }
    }

    fun verify(context: Context, slot: Slot, uri: Uri, checkActive: () -> Unit) =
        EmbeddedProProjectFile.verifyLinkOriginal(context, uri, slot.source, checkActive)

    private fun keepReadable(
        context: Context, uri: Uri, checkActive: () -> Unit
    ): ProLinkGrantLeases.Lease? {
        checkActive()
        if (uri.authority == context.packageName + ".nativework") {
            if (ProOraSourceStore.requireSource(context, uri) || EmbeddedCollageFile.requireSource(context, uri) ||
                EmbeddedProSources.isAcceptedSource(context, uri)) return null
            throw IOException("This app source is unavailable for a permanent link.")
        }
        if (ownedMedia(context, uri)) return null

        val resolver = context.contentResolver
        fun alreadyHeld() = resolver.persistedUriPermissions.any { it.isReadPermission && it.uri == uri }
        fun release() {
            try {
                resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) { }
        }
        return grants.hold(context.packageName + "|" + uri, ::alreadyHeld, acquire = {
            checkActive()
            var acquiredHere = false
            try {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                acquiredHere = true
                if (!alreadyHeld()) throw IOException("This provider did not keep the original available.")
            } catch (failure: Throwable) {
                if (acquiredHere) release()
                if (failure is SecurityException) {
                    throw IOException("Choose an original that this provider lets Pro keep available.", failure)
                }
                throw failure
            }
        }, release = ::release)
    }

    private fun ownedMedia(context: Context, uri: Uri): Boolean {
        if (uri.authority != MediaStore.AUTHORITY || uri.lastPathSegment?.toLongOrNull() == null ||
            uri.query != null || uri.fragment != null) return false
        return try {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME),
                null, null, null)?.use { cursor ->
                cursor.moveToFirst() && cursor.getString(0) == context.packageName
            } == true
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

}
