package com.greenezone.gzphotoeditor.editor

import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Attempt
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Bytes
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Destination
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Failure
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.FrozenItem
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.JobStatus
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Output
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.OutputPlan
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Phase
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Publication
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Rendering
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Snapshot
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.Stage
import com.greenezone.gzphotoeditor.editor.RegularBatchExport.StagePixelSize
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.FilterOutputStream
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

/** Versioned bounded batch snapshots. The caller owns the stream and atomic publication. */
internal object RegularBatchExportCodec {
    const val MAX_WIRE_BYTES = 64L * 1024 * 1024
    private const val MAGIC = 0x475A424A // GZBJ
    private const val LEGACY_NAMES_VERSION = 1
    private const val NUMBERED_NAMES_VERSION = 2
    private const val STAGE_DIMENSIONS_VERSION = 3
    private const val JPEG_CREDIT_VERSION = 4
    private const val DISPLAY_P3_PNG_VERSION = 5
    private const val NATIVE_PNG16_VERSION = 6
    private const val NATIVE_DISPLAY_P3_PNG16_VERSION = 7
    private const val BAYER_DNG_PNG16_VERSION = 8
    private const val DISPLAY_P3_INPUT_PNG16_VERSION = 9
    private const val MIXED_INPUT_PNG16_VERSION = 10
    private const val NATIVE_TIFF16_VERSION = 11
    private const val PAIRED_NATIVE_VERSION = 12
    private const val INDEPENDENT_PAIRED_PROFILES_VERSION = 13
    private const val TIFF16_INPUT_VERSION = 14
    private const val JPEG_COPYRIGHT_VERSION = 15
    private const val NATIVE_SIZED_OUTPUT_VERSION = 16
    private const val LINEAR_DNG_PNG16_VERSION = 17
    private const val CAMERA_RAW_PNG16_VERSION = 18
    private const val CUSTOM_SIZE_VERSION = 19
    private const val NATIVE_RIGHTS_VERSION = 20
    private const val RAW_NATIVE_OUTPUT_VERSION = 21
    private const val JPEG_TITLE_CAPTION_VERSION = 22
    private const val NATIVE_TITLE_CAPTION_VERSION = 23
    private const val ORDINARY_TIFF_CATALOG_METADATA_VERSION = 24
    private const val ORDINARY_PNG_CATALOG_METADATA_VERSION = 25
    private const val OUTPUT_BASENAME_VERSION = 26
    private const val SKIPPED_PREPARATION_VERSION = 27
    private const val SKIPPED_UNCONFIRMED_DESTINATION_VERSION = 28
    private const val DESTINATION_SETUP_UNCONFIRMED = "DESTINATION_SETUP_UNCONFIRMED"
    private const val MAX_JPEG_COPYRIGHT_BYTES = RegularCatalog.MAX_COPYRIGHT_NOTICE_CHARS * 4
    private const val MAX_JPEG_CREDIT_BYTES = RegularJpegRights.MAX_CREDIT * 4
    private const val SHA_BYTES = 32
    private const val HEXTEXT = "0123456789abcdef"

    data class Identity(val payloadSha256: String, val byteLength: Long) {
        init {
            require(payloadSha256.length == SHA_BYTES * 2 && payloadSha256.all { it in HEXTEXT } &&
                byteLength in 1L..MAX_WIRE_BYTES)
        }
    }

    data class Decoded(val job: RegularBatchExport, val identity: Identity)

    class Malformed(message: String, cause: Throwable? = null) : IOException(message, cause)
    class Stale : IOException("The stored batch snapshot has changed.")

    /** The digest footer covers the exact preceding canonical bytes. */
    fun write(job: RegularBatchExport, destination: OutputStream, checkActive: () -> Unit = {}): Identity {
        checkActive()
        val counter = LimitedOutput(destination)
        val hash = MessageDigest.getInstance("SHA-256")
        val digest = DigestOutputStream(counter, hash)
        val out = DataOutputStream(digest)
        val snapshot = job.snapshot
        out.writeInt(MAGIC)
        val names = snapshot.numberedNames
        val hasSizes = snapshot.items.any { item -> item.outputs.any { it.stage?.pixelSize != null } }
        val hasCredit = snapshot.items.any { item -> item.outputs.any { it.plan.jpegCreditLine != null } }
        val hasCopyright = snapshot.items.any { item -> item.outputs.any { it.plan.jpegCopyrightNotice != null } }
        val hasDisplayP3 = snapshot.items.any { item -> item.outputs.any { it.plan.displayP3Png } }
        val firstSource = snapshot.items.first().source
        val nativePrecision = firstSource.precisionFormat != null
        val firstOutputs = snapshot.items.first().outputs
        val pairedNative = nativePrecision && firstOutputs.size == 2
        val nativeTiff16 = firstOutputs.first().plan.nativeTiff16Profile != null
        val raw = firstSource.isRaw
        val cameraRaw = raw && snapshot.items.any { it.source.rawCamera != null }
        val linearDng = raw && snapshot.items.any { it.source.linearDng != null }
        val extendedRaw = raw && (nativeTiff16 || pairedNative || hasDisplayP3)
        val p3Input = firstSource.png16DisplayP3 != null
        val mixedPng16Input = firstSource.precisionFormat == RegularPrecisionFormat.PNG16 &&
            snapshot.items.any { it.source.png16Profile != firstSource.png16Profile }
        val tiffInput = firstSource.tiff16 != null
        val version = when {
            extendedRaw -> RAW_NATIVE_OUTPUT_VERSION
            tiffInput -> TIFF16_INPUT_VERSION
            pairedNative && differentPairProfiles(firstOutputs) -> INDEPENDENT_PAIRED_PROFILES_VERSION
            pairedNative -> PAIRED_NATIVE_VERSION
            nativeTiff16 -> NATIVE_TIFF16_VERSION
            mixedPng16Input -> MIXED_INPUT_PNG16_VERSION
            p3Input -> DISPLAY_P3_INPUT_PNG16_VERSION
            raw -> BAYER_DNG_PNG16_VERSION
            nativePrecision && hasDisplayP3 -> NATIVE_DISPLAY_P3_PNG16_VERSION
            nativePrecision -> NATIVE_PNG16_VERSION
            hasCopyright -> JPEG_COPYRIGHT_VERSION
            hasDisplayP3 -> DISPLAY_P3_PNG_VERSION
            hasCredit -> JPEG_CREDIT_VERSION
            hasSizes -> STAGE_DIMENSIONS_VERSION
            names != null -> NUMBERED_NAMES_VERSION
            else -> LEGACY_NAMES_VERSION
        }
        val sizedNative = nativePrecision && hasNonOriginalSize(snapshot.items)
        val layout = when {
            extendedRaw -> RAW_NATIVE_OUTPUT_VERSION
            cameraRaw -> CAMERA_RAW_PNG16_VERSION
            linearDng -> LINEAR_DNG_PNG16_VERSION
            sizedNative -> NATIVE_SIZED_OUTPUT_VERSION
            else -> version
        }
        val customSizes = hasCustomSizes(snapshot.items)
        val hasNativeRights = snapshot.items.any { item -> item.outputs.any { it.plan.nativeRights != null } }
        val hasTitleCaption = snapshot.items.any { item -> item.outputs.any { it.plan.titleCaption != null } }
        val hasOrdinaryMetadata = snapshot.items.any { item ->
            item.outputs.any { it.plan.ordinaryCatalogMetadata != null }
        }
        val hasBasenameOverrides = snapshot.items.any { item -> item.outputs.any { it.plan.basenameOverride != null } }
        val hasPngMetadata = snapshot.items.any { item ->
            item.outputs.any { it.plan.settings.format == ImageExportFormat.PNG && it.plan.ordinaryCatalogMetadata != null }
        }
        val sizeLayout = if (customSizes) CUSTOM_SIZE_VERSION else layout
        val rightsLayout = if (hasNativeRights) NATIVE_RIGHTS_VERSION else sizeLayout
        val schema = when {
            !hasTitleCaption -> rightsLayout
            nativePrecision -> NATIVE_TITLE_CAPTION_VERSION
            else -> JPEG_TITLE_CAPTION_VERSION
        }
        val declaredSchema = when {
            hasPngMetadata -> ORDINARY_PNG_CATALOG_METADATA_VERSION
            hasOrdinaryMetadata -> ORDINARY_TIFF_CATALOG_METADATA_VERSION
            else -> schema
        }
        val outputLayout = if (hasBasenameOverrides) OUTPUT_BASENAME_VERSION else declaredSchema
        val skippedSchema = skipLayout(snapshot.items)
        out.writeShort(skippedSchema ?: outputLayout)
        if (skippedSchema != null) out.writeByte(outputLayout)
        if (hasBasenameOverrides) out.writeByte(declaredSchema)
        if (hasOrdinaryMetadata) out.writeByte(schema)
        if (hasTitleCaption) out.writeByte(rightsLayout)
        if (hasNativeRights) out.writeByte(sizeLayout)
        if (customSizes) out.writeByte(layout)
        if (extendedRaw || cameraRaw || linearDng) out.writeByte(if (sizedNative) 1 else 0)
        else if (sizedNative) out.writeByte(version)
        if (tiffInput || extendedRaw) out.writeByte(when {
            pairedNative -> 2
            nativeTiff16 -> 1
            else -> 0
        })
        out.uuid(snapshot.jobId)
        out.writeLong(snapshot.revision)
        out.text(snapshot.status.name)
        out.text(snapshot.rendering.name)
        val wireHasSizes = version >= STAGE_DIMENSIONS_VERSION
        val wireHasInputProfile = !extendedRaw &&
            (tiffInput || version == MIXED_INPUT_PNG16_VERSION || nativeTiff16 || pairedNative)
        val wireHasPngOutputProfile = extendedRaw || tiffInput ||
            version in DISPLAY_P3_INPUT_PNG16_VERSION..MIXED_INPUT_PNG16_VERSION ||
            version == DISPLAY_P3_PNG_VERSION || version == JPEG_COPYRIGHT_VERSION || pairedNative
        if (wireHasSizes) out.writeByte(if (names == null) 0 else 1)
        if (names != null) out.text(names.prefix)
        out.writeInt(snapshot.items.size)
        for (item in snapshot.items) {
            checkActive()
            out.uuid(item.id)
            out.writeLong(item.version)
            out.uuid(item.revisionId)
            when (val origin = item.origin) {
                RegularCatalog.ItemOrigin.Original -> out.writeByte(0)
                is RegularCatalog.ItemOrigin.VirtualCopy -> {
                    out.writeByte(1)
                    out.uuid(origin.sourceItemId)
                }
                RegularCatalog.ItemOrigin.Unrecorded -> out.writeByte(2)
            }
            val source = item.source
            out.uuid(source.id)
            out.text(source.uri)
            out.sha(source.sha256)
            out.writeLong(source.byteLength)
            if (nativePrecision) {
                if (wireHasInputProfile) out.writeByte(if (source.managedProfile == PrecisionTiff16.ColorSpace.DISPLAY_P3) 1 else 0)
                if (extendedRaw || cameraRaw) {
                    val camera = source.rawCamera
                    out.writeByte(if (camera != null) 2 else if (source.linearDng != null) 1 else 0)
                    if (camera != null) out.text(camera.format.name)
                } else if (linearDng) out.writeByte(if (source.linearDng != null) 1 else 0)
                val dimensions = requireNotNull(source.precisionIdentity())
                out.writeInt(dimensions.width)
                out.writeInt(dimensions.height)
            }
            out.text(item.recipe)
            out.writeInt(item.outputs.size)
            for (output in item.outputs) {
                checkActive()
                out.output(output, wireHasSizes, version >= JPEG_CREDIT_VERSION, wireHasPngOutputProfile,
                    nativeTiff16 || (pairedNative && output.plan.nativeTiff16Profile != null), hasCopyright, customSizes,
                    hasNativeRights, hasTitleCaption, hasOrdinaryMetadata, hasBasenameOverrides)
            }
        }
        checkActive()
        val checksum = hash.digest()
        digest.on(false)
        out.write(checksum)
        checkActive()
        return Identity(checksum.hex(), counter.count)
    }

    /**
     * Validates schema, bounds, full checksum, canonical model and physical EOF before returning.
     * An optional expected identity detects replacement with another valid snapshot.
     */
    fun read(
        source: InputStream, expected: Identity? = null, checkActive: () -> Unit = {}
    ): Decoded = try {
        checkActive()
        val counter = LimitedInput(source)
        val hash = MessageDigest.getInstance("SHA-256")
        val digest = DigestInputStream(counter, hash)
        val input = DataInputStream(digest)
        require(input.readInt() == MAGIC) { "Unsupported batch journal." }
        val storedSchema = input.readUnsignedShort()
        val skipped = storedSchema == SKIPPED_PREPARATION_VERSION ||
            storedSchema == SKIPPED_UNCONFIRMED_DESTINATION_VERSION
        val outerSchema = if (skipped) input.readUnsignedByte() else storedSchema
        val hasBasenameOverrides = outerSchema == OUTPUT_BASENAME_VERSION
        val declaredSchema = if (hasBasenameOverrides) input.readUnsignedByte() else outerSchema
        val expectsPngMetadata = declaredSchema == ORDINARY_PNG_CATALOG_METADATA_VERSION
        val hasOrdinaryMetadata = expectsPngMetadata || declaredSchema == ORDINARY_TIFF_CATALOG_METADATA_VERSION
        val schema = if (hasOrdinaryMetadata) input.readUnsignedByte() else declaredSchema
        val nativeTitleCaption = schema == NATIVE_TITLE_CAPTION_VERSION
        val hasTitleCaption = schema == JPEG_TITLE_CAPTION_VERSION || nativeTitleCaption
        val rightsLayout = if (hasTitleCaption) input.readUnsignedByte() else schema
        val hasNativeRights = rightsLayout == NATIVE_RIGHTS_VERSION
        val sizeLayout = if (hasNativeRights) input.readUnsignedByte() else rightsLayout
        val customSizes = sizeLayout == CUSTOM_SIZE_VERSION
        val headerVersion = if (customSizes) input.readUnsignedByte() else sizeLayout
        val extendedRaw = headerVersion == RAW_NATIVE_OUTPUT_VERSION
        require(extendedRaw || headerVersion in LEGACY_NAMES_VERSION..CAMERA_RAW_PNG16_VERSION) {
            "Unsupported batch journal."
        }
        val linearDng = headerVersion == LINEAR_DNG_PNG16_VERSION
        val cameraRaw = headerVersion == CAMERA_RAW_PNG16_VERSION
        val sizedNative = headerVersion == NATIVE_SIZED_OUTPUT_VERSION ||
            ((extendedRaw || linearDng || cameraRaw) && input.readFlag("native RAW output sizes"))
        val version = when {
            extendedRaw -> RAW_NATIVE_OUTPUT_VERSION
            linearDng || cameraRaw -> BAYER_DNG_PNG16_VERSION
            sizedNative -> input.boundedNativeLayout()
            else -> headerVersion
        }
        val hasSizes = version >= STAGE_DIMENSIONS_VERSION
        val hasCredit = version >= JPEG_CREDIT_VERSION
        val hasCopyright = version == JPEG_COPYRIGHT_VERSION
        val p3Input = version == DISPLAY_P3_INPUT_PNG16_VERSION
        val mixedPng16Input = version == MIXED_INPUT_PNG16_VERSION
        val tiffInput = version == TIFF16_INPUT_VERSION
        val nativeOutputMode = if (extendedRaw || tiffInput) input.readUnsignedByte() else 0
        require(nativeOutputMode in 0..2) { "Invalid native batch output mode." }
        val nativeTiff16 = version == NATIVE_TIFF16_VERSION || nativeOutputMode == 1
        val independentPairProfiles = version == INDEPENDENT_PAIRED_PROFILES_VERSION
        val pairedNative = version == PAIRED_NATIVE_VERSION || independentPairProfiles || nativeOutputMode == 2
        val hasDisplayP3Flag = extendedRaw || hasCopyright || tiffInput || version == DISPLAY_P3_PNG_VERSION ||
            p3Input || mixedPng16Input || pairedNative
        val nativePrecision = extendedRaw || version in NATIVE_PNG16_VERSION..TIFF16_INPUT_VERSION
        require(!hasOrdinaryMetadata || !nativePrecision) { "Ordinary Catalog metadata requires an ordinary batch." }
        require(!hasTitleCaption || nativeTitleCaption == nativePrecision) {
            "The title and caption do not match the batch output format."
        }
        val nativePng16 = nativePrecision && !nativeTiff16 && !pairedNative
        val nativeDisplayP3 = version == NATIVE_DISPLAY_P3_PNG16_VERSION
        val bayerDng = extendedRaw || version == BAYER_DNG_PNG16_VERSION
        val jobId = input.uuid()
        val revision = input.readLong()
        val status = input.enumeration<JobStatus>()
        val rendering = input.enumeration<Rendering>()
        val numbered = version == NUMBERED_NAMES_VERSION || (hasSizes && input.readFlag("numbered names"))
        val names = if (numbered) {
            RegularBatchNumberedNames.readCanonical(input.text(RegularBatchNumberedNames.MAX_PREFIX_BYTES))
                ?: throw Malformed("Invalid numbered batch prefix.")
        } else null
        val count = input.boundedInt(1, RegularBatchExport.MAX_ITEMS)
        var recipeBytes = 0L
        val items = List(count) {
            checkActive()
            val id = input.uuid()
            val itemVersion = input.readLong()
            val revisionId = input.uuid()
            val origin = when (input.readUnsignedByte()) {
                0 -> RegularCatalog.ItemOrigin.Original
                1 -> RegularCatalog.ItemOrigin.VirtualCopy(input.uuid())
                2 -> RegularCatalog.ItemOrigin.Unrecorded
                else -> throw Malformed("Invalid batch item origin.")
            }
            val sourceId = input.uuid()
            val sourceUri = input.uri()
            val sourceSha = input.sha()
            val sourceLength = input.readLong()
            val sourceDisplayP3 = p3Input || (!extendedRaw &&
                (tiffInput || mixedPng16Input || nativeTiff16 || pairedNative) && input.readFlag("source Display P3"))
            val asset = when {
                tiffInput -> RegularCatalog.SourceAsset(sourceId, sourceUri, sourceSha, sourceLength,
                    tiff16 = RegularCatalog.Tiff16(input.readInt(), input.readInt(),
                        if (sourceDisplayP3) RegularWorkingProfile.DISPLAY_P3 else RegularWorkingProfile.SRGB))
                sourceDisplayP3 -> RegularCatalog.SourceAsset(sourceId, sourceUri, sourceSha, sourceLength,
                    png16DisplayP3 = RegularCatalog.Png16DisplayP3(input.readInt(), input.readInt()))
                bayerDng -> {
                    val type = if (extendedRaw || cameraRaw) input.readUnsignedByte()
                        else if (linearDng && input.readFlag("LinearRaw DNG source")) 1 else 0
                    val camera = if (type == 2) {
                        val name = decodeText(input.textBytes(64))
                        RegularRawCameraCapability.entries.singleOrNull { it.format.name == name }
                            ?: throw Malformed("Invalid batch camera RAW format.")
                    } else null
                    val width = input.readInt()
                    val height = input.readInt()
                    when (type) {
                        0 -> RegularCatalog.SourceAsset(sourceId, sourceUri, sourceSha, sourceLength,
                            bayerDng = RegularCatalog.BayerDng(width, height))
                        1 -> RegularCatalog.SourceAsset(sourceId, sourceUri, sourceSha, sourceLength,
                            linearDng = RegularCatalog.LinearDng(width, height))
                        2 -> {
                            require(checkNotNull(camera).matchesDimensions(width, height)) {
                                "Invalid batch camera RAW dimensions."
                            }
                            RegularCatalog.SourceAsset(sourceId, sourceUri, sourceSha, sourceLength, rawCamera = camera)
                        }
                        else -> throw Malformed("Invalid batch RAW source type.")
                    }
                }
                nativePrecision -> RegularCatalog.SourceAsset(sourceId, sourceUri, sourceSha, sourceLength,
                    png16Srgb = RegularCatalog.Png16Srgb(input.readInt(), input.readInt()))
                else -> RegularCatalog.SourceAsset(sourceId, sourceUri, sourceSha, sourceLength)
            }
            val limit = minOf(RegularBatchExport.MAX_RECIPE_ITEM_BYTES.toLong(),
                RegularBatchExport.MAX_RECIPE_BYTES - recipeBytes).toInt()
            val encodedRecipe = input.textBytes(limit)
            recipeBytes += encodedRecipe.size
            val recipe = decodeText(encodedRecipe)
            val outputCount = input.boundedInt(1, RegularBatchExport.MAX_OUTPUTS_PER_ITEM)
            require(!nativePrecision || outputCount == (if (pairedNative) 2 else 1)) {
                "The native batch output count does not match its journal version."
            }
            val outputs = List(outputCount) {
                checkActive()
                input.output(numbered, hasSizes, hasCredit, hasDisplayP3Flag, nativePng16, nativeDisplayP3,
                    nativeTiff16, pairedNative, hasCopyright, customSizes, hasNativeRights, hasTitleCaption,
                    hasOrdinaryMetadata, hasBasenameOverrides)
            }
            FrozenItem(id, itemVersion, revisionId, origin, asset, recipe, outputs)
        }
        checkActive()
        val checksum = hash.digest()
        digest.on(false)
        val stored = ByteArray(SHA_BYTES).also(input::readFully)
        require(MessageDigest.isEqual(checksum, stored) && input.read() == -1) { "Batch checksum or EOF mismatch." }
        require(version != STAGE_DIMENSIONS_VERSION ||
            items.any { item -> item.outputs.any { it.stage?.pixelSize != null } }) {
            "The batch journal has no staged dimension receipt."
        }
        require(version != JPEG_CREDIT_VERSION || items.any { item -> item.outputs.any { it.plan.jpegCreditLine != null } }) {
            "The batch journal has no frozen JPEG credit."
        }
        require(!hasCopyright || items.any { item -> item.outputs.any { it.plan.jpegCopyrightNotice != null } }) {
            "The batch journal has no frozen JPEG copyright."
        }
        require(!hasNativeRights || items.any { item -> item.outputs.any { it.plan.nativeRights != null } }) {
            "The batch journal has no frozen 16-bit output rights."
        }
        require((if (skipped) storedSchema else null) == skipLayout(items)) {
            "Skipped outputs do not match the batch journal layout."
        }
        require(!hasBasenameOverrides || items.any { item -> item.outputs.any { it.plan.basenameOverride != null } }) {
            "The batch journal has no output basename override."
        }
        require(!hasTitleCaption || items.any { item -> item.outputs.any { it.plan.titleCaption != null } }) {
            "The batch journal has no frozen title or caption."
        }
        if (hasOrdinaryMetadata) {
            val formats = items.flatMap { item ->
                item.outputs.mapNotNull { output ->
                    output.plan.settings.format.takeIf { output.plan.ordinaryCatalogMetadata != null }
                }
            }
            require(formats.isNotEmpty() && (ImageExportFormat.PNG in formats) == expectsPngMetadata) {
                "The frozen ordinary Catalog metadata does not match the batch journal layout."
            }
        }
        require(version != DISPLAY_P3_PNG_VERSION || items.any { item -> item.outputs.any { it.plan.displayP3Png } }) {
            "The batch journal has no frozen Display P3 PNG output."
        }
        require(!mixedPng16Input || (items.any { it.source.png16Srgb != null } &&
            items.any { it.source.png16DisplayP3 != null })) { "The batch journal has no mixed PNG16 input profiles." }
        require(!cameraRaw || items.any { it.source.rawCamera != null }) {
            "The batch journal has no camera RAW original."
        }
        require(!linearDng || items.any { it.source.linearDng != null }) {
            "The DNG batch journal has no LinearRaw original."
        }
        require(customSizes == hasCustomSizes(items)) { "The custom batch sizes do not match the journal version." }
        require(!nativePrecision || sizedNative == hasNonOriginalSize(items)) {
            "The native batch sizes do not match the journal version."
        }
        val identity = Identity(checksum.hex(), counter.count)
        val job = RegularBatchExport.adopt(Snapshot(jobId, revision, status, rendering, items, names), checkActive)
        val firstOutputs = job.items.first().outputs
        require(!extendedRaw || nativeTiff16 || pairedNative || firstOutputs.single().plan.displayP3Png) {
            "The extended RAW journal must contain TIFF16 or Display P3 PNG16 output."
        }
        require(!pairedNative || extendedRaw || tiffInput || differentPairProfiles(firstOutputs) == independentPairProfiles) {
            "The frozen PNG16 and TIFF16 profiles do not match the batch journal version."
        }
        if (expected != null && expected != identity) throw Stale()
        Decoded(job, identity)
    } catch (error: EOFException) {
        throw Malformed("Truncated batch journal.", error)
    } catch (error: CharacterCodingException) {
        throw Malformed("Batch text contains invalid UTF-8.", error)
    } catch (error: IllegalArgumentException) {
        throw Malformed(error.message ?: "Invalid batch journal.", error)
    }

    private fun differentPairProfiles(outputs: List<Output>): Boolean {
        val pngProfile = if (outputs[0].plan.displayP3Png) PrecisionTiff16.ColorSpace.DISPLAY_P3
            else PrecisionTiff16.ColorSpace.SRGB
        return pngProfile != outputs[1].plan.nativeTiff16Profile
    }

    private fun DataOutputStream.output(
        output: Output, hasSizes: Boolean, hasCredit: Boolean, hasDisplayP3: Boolean,
        nativeTiff16: Boolean, hasCopyright: Boolean, customSizes: Boolean, hasNativeRights: Boolean,
        hasTitleCaption: Boolean, hasOrdinaryMetadata: Boolean, hasBasenameOverrides: Boolean
    ) {
        val plan = output.plan
        uuid(plan.id)
        text(plan.stem)
        text(plan.scopeUri)
        val settings = plan.settings
        text(settings.format.name)
        text(settings.preset.name)
        text(settings.placement.name)
        text(settings.background.name)
        writeByte(settings.quality)
        if (customSizes) {
            val explicit = settings.customSize
            writeByte(if (explicit == null) 0 else 1)
            if (explicit != null) {
                writeInt(explicit.width)
                writeInt(explicit.height)
            }
        }
        if (hasCredit) {
            val credit = plan.jpegCreditLine
            writeByte(if (credit == null) 0 else 1)
            if (credit != null) text(credit)
        }
        if (hasCopyright) {
            val copyright = plan.jpegCopyrightNotice
            writeByte(if (copyright == null) 0 else 1)
            if (copyright != null) text(copyright)
        }
        if (hasNativeRights) {
            val credit = plan.nativeRights?.creditLine
            val copyright = plan.nativeRights?.copyrightNotice
            writeByte(if (credit == null) 0 else 1)
            if (credit != null) text(credit)
            writeByte(if (copyright == null) 0 else 1)
            if (copyright != null) text(copyright)
        }
        if (hasTitleCaption) {
            val selected = plan.titleCaption
            writeByte(if (selected == null) 0 else 1)
            selected?.let {
                text(it.title)
                writeByte(if (it.caption.isEmpty()) 0 else 1)
                if (it.caption.isNotEmpty()) text(it.caption)
            }
        }
        if (hasDisplayP3) writeByte(if (plan.displayP3Png) 1 else 0)
        if (nativeTiff16) text(requireNotNull(plan.nativeTiff16Profile).name)
        if (hasOrdinaryMetadata) ordinaryCatalogMetadata(plan.ordinaryCatalogMetadata)
        if (hasBasenameOverrides) {
            val basename = plan.basenameOverride
            writeByte(if (basename == null) 0 else 1)
            if (basename != null) text(basename)
        }
        text(output.phase.name)
        writeByte(if (output.stage == null) 0 else 1)
        output.stage?.let {
            uuid(it.id)
            bytes(it.bytes)
            if (hasSizes) {
                val size = it.pixelSize
                writeByte(if (size == null) 0 else 1)
                if (size != null) {
                    writeInt(size.width)
                    writeInt(size.height)
                }
            }
        }
        writeByte(output.attempts.size)
        for (attempt in output.attempts) {
            uuid(attempt.id)
            val dest = attempt.destination
            text(dest.scopeUri)
            text(dest.uri)
            text(dest.objectKey)
        }
        if (output.phase == Phase.VERIFIED) {
            val publication = requireNotNull(output.publication)
            uuid(publication.attemptId)
            bytes(publication.independentlyRead)
        }
        if (output.phase == Phase.FAILED || output.phase == Phase.SKIPPED) {
            val reservation = output.skippedDestinationSetup
            if (reservation == null) text(requireNotNull(output.failure).name)
            else {
                text(DESTINATION_SETUP_UNCONFIRMED)
                uuid(reservation)
            }
        }
    }

    private fun DataInputStream.readFlag(field: String): Boolean = when (readUnsignedByte()) {
        0 -> false
        1 -> true
        else -> throw Malformed("Invalid batch " + field + " flag.")
    }

    private fun DataInputStream.output(
        numbered: Boolean, hasSizes: Boolean, hasCredit: Boolean, hasDisplayP3: Boolean,
        nativePng16: Boolean, nativeDisplayP3: Boolean, nativeTiff16: Boolean, pairedNative: Boolean,
        hasCopyright: Boolean, customSizes: Boolean, hasNativeRights: Boolean, hasTitleCaption: Boolean,
        hasOrdinaryMetadata: Boolean, hasBasenameOverrides: Boolean
    ): Output {
        val id = uuid()
        val stem = text(RegularBatchExport.MAX_STEM_BYTES)
        val scope = uri()
        val settings = ExportSettings(
            enumeration<ImageExportFormat>(),
            enumeration<SocialPreset>(),
            enumeration<ExportPlacement>(),
            enumeration<ExportBackground>(),
            readUnsignedByte(),
            if (customSizes && readFlag("custom output dimensions")) ExportPixelSize(readInt(), readInt()) else null
        )
        val credit = if (hasCredit && readFlag("JPEG credit")) text(MAX_JPEG_CREDIT_BYTES) else null
        val copyright = if (hasCopyright && readFlag("JPEG copyright")) text(MAX_JPEG_COPYRIGHT_BYTES) else null
        val nativeCredit = if (hasNativeRights && readFlag("16-bit credit")) text(MAX_JPEG_CREDIT_BYTES) else null
        val nativeCopyright = if (hasNativeRights && readFlag("16-bit copyright")) text(MAX_JPEG_COPYRIGHT_BYTES) else null
        val nativeRights = if (nativeCredit != null || nativeCopyright != null)
            RegularJpegRights(creditLine = nativeCredit, copyrightNotice = nativeCopyright) else null
        val titleCaption = if (hasTitleCaption && readFlag("title and caption")) {
            val title = text(RegularCatalog.MAX_NAME_CHARS * 4)
            val caption = if (readFlag("caption")) text(RegularCatalog.MAX_DESCRIPTION_CHARS * 4) else ""
            RegularCatalogXmp.TitleCaption(title, caption)
        } else null
        val displayP3Png = nativeDisplayP3 || (hasDisplayP3 && readFlag("Display P3 PNG"))
        val tiffProfile = if (nativeTiff16 || (pairedNative && settings.format == ImageExportFormat.TIFF)) {
            enumeration<PrecisionTiff16.ColorSpace>()
        } else null
        val png16 = nativePng16 || (pairedNative && settings.format == ImageExportFormat.PNG)
        val ordinaryMetadata = if (hasOrdinaryMetadata) ordinaryCatalogMetadata() else null
        val basename = if (hasBasenameOverrides && readFlag("output basename")) {
            text(RegularBatchNumberedNames.MAX_PREFIX_BYTES)
        } else null
        val phase = enumeration<Phase>()
        val stage = when (readUnsignedByte()) {
            0 -> null
            1 -> {
                val id = uuid()
                val bytes = bytes()
                val size = if (hasSizes && readFlag("stage dimensions")) StagePixelSize(readInt(), readInt()) else null
                Stage(id, bytes, size)
            }
            else -> throw Malformed("Invalid batch stage flag.")
        }
        val attemptCount = readUnsignedByte()
        require(attemptCount <= RegularBatchExport.MAX_ATTEMPTS_PER_OUTPUT)
        val attempts = List(attemptCount) {
            Attempt(uuid(), Destination(uri(), uri(), text(RegularBatchExport.MAX_KEY_BYTES)))
        }
        val receipt = if (phase == Phase.VERIFIED) {
            val target = attempts.lastOrNull() ?: throw Malformed("The batch receipt has no attempt.")
            Publication(uuid(), target.destination, bytes())
        } else null
        val reason = if (phase == Phase.FAILED || phase == Phase.SKIPPED) text(64) else null
        val skippedReservation = if (reason == DESTINATION_SETUP_UNCONFIRMED) {
            require(phase == Phase.SKIPPED) { "Only a skipped output may retain an unconfirmed destination." }
            uuid()
        } else null
        val failure = if (reason != null && skippedReservation == null) enumValueOf<Failure>(reason) else null
        val native = png16 || tiffProfile != null
        return Output(OutputPlan(id, stem, scope, settings, numbered, credit, displayP3Png, png16, tiffProfile, copyright,
            nativeRights, jpegTitleCaption = titleCaption.takeUnless { native },
            nativeTitleCaption = titleCaption.takeIf { native },
            ordinaryCatalogMetadata = ordinaryMetadata, basenameOverride = basename), phase, stage, attempts, receipt,
            failure, skippedDestinationSetup = skippedReservation)
    }

    private fun skipLayout(items: List<FrozenItem>): Int? = when {
        items.any { item -> item.outputs.any { it.skippedDestinationSetup != null } } ->
            SKIPPED_UNCONFIRMED_DESTINATION_VERSION
        items.any { item -> item.outputs.any { it.phase == Phase.SKIPPED } } -> SKIPPED_PREPARATION_VERSION
        else -> null
    }

    private fun hasCustomSizes(items: List<FrozenItem>): Boolean =
        items.any { item -> item.outputs.any { it.plan.settings.customSize != null } }

    private fun hasNonOriginalSize(items: List<FrozenItem>): Boolean =
        items.any { item -> item.outputs.any {
            it.plan.settings.preset != SocialPreset.ORIGINAL || it.plan.settings.customSize != null
        } }

    private fun DataOutputStream.ordinaryCatalogMetadata(metadata: RegularBatchCatalogMetadata?) {
        val credit = metadata?.rights?.creditLine
        val copyright = metadata?.rights?.copyrightNotice
        val titleCaption = metadata?.titleCaption
        val flags = (if (credit != null) 1 else 0) or (if (copyright != null) 2 else 0) or
            (if (titleCaption != null) 4 else 0)
        writeByte(flags)
        if (credit != null) text(credit)
        if (copyright != null) text(copyright)
        titleCaption?.let {
            text(it.title)
            writeByte(if (it.caption.isEmpty()) 0 else 1)
            if (it.caption.isNotEmpty()) text(it.caption)
        }
    }

    private fun DataInputStream.ordinaryCatalogMetadata(): RegularBatchCatalogMetadata? {
        val flags = readUnsignedByte()
        require(flags in 0..7) { "Invalid ordinary Catalog metadata flags." }
        if (flags == 0) return null
        val credit = if ((flags and 1) != 0) text(MAX_JPEG_CREDIT_BYTES) else null
        val copyright = if ((flags and 2) != 0) text(MAX_JPEG_COPYRIGHT_BYTES) else null
        val rights = if (credit != null || copyright != null)
            RegularJpegRights(creditLine = credit, copyrightNotice = copyright) else null
        val titleCaption = if ((flags and 4) != 0) {
            val title = text(RegularCatalog.MAX_NAME_CHARS * 4)
            val caption = if (readFlag("ordinary Catalog caption")) text(RegularCatalog.MAX_DESCRIPTION_CHARS * 4) else ""
            RegularCatalogXmp.TitleCaption(title, caption)
        } else null
        return RegularBatchCatalogMetadata(rights, titleCaption)
    }

    private fun DataInputStream.boundedNativeLayout(): Int = readUnsignedByte().also {
        require(it in NATIVE_PNG16_VERSION..TIFF16_INPUT_VERSION) { "Invalid native batch layout." }
    }

    private fun DataInputStream.boundedInt(min: Int, max: Int): Int = readInt().also {
        require(it in min..max) { "Batch field length or count exceeds its limit." }
    }

    private fun DataOutputStream.uuid(id: UUID) {
        writeLong(id.mostSignificantBits)
        writeLong(id.leastSignificantBits)
    }

    private fun DataInputStream.uuid() = UUID(readLong(), readLong())

    private fun DataOutputStream.text(value: String) {
        val raw = value.toByteArray(Charsets.UTF_8)
        writeInt(raw.size)
        write(raw)
    }

    private fun DataInputStream.textBytes(limit: Int): ByteArray = ByteArray(boundedInt(1, limit)).also(::readFully)

    private fun decodeText(data: ByteArray): String = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(data)).toString()

    private fun DataInputStream.text(limit: Int): String = decodeText(textBytes(limit))
    private fun DataInputStream.uri(): String = text(RegularBatchExport.MAX_URI_BYTES)
    private inline fun <reified T : Enum<T>> DataInputStream.enumeration(): T = enumValueOf<T>(text(64))

    private fun DataOutputStream.sha(value: String) {
        val raw = ByteArray(SHA_BYTES) { index ->
            val offset = index * 2
            ((HEXTEXT.indexOf(value[offset]) shl 4) or HEXTEXT.indexOf(value[offset + 1])).toByte()
        }
        write(raw)
    }

    private fun DataInputStream.sha(): String = ByteArray(SHA_BYTES).also(::readFully).hex()

    private fun ByteArray.hex(): String = buildString(size * 2) {
        for (byte in this@hex) {
            val value = byte.toInt() and 255
            append(HEXTEXT[value ushr 4])
            append(HEXTEXT[value and 15])
        }
    }

    private fun DataOutputStream.bytes(identity: Bytes) {
        sha(identity.sha256)
        writeLong(identity.length)
    }

    private fun DataInputStream.bytes(): Bytes = Bytes(sha(), readLong())

    private class LimitedOutput(output: OutputStream) : FilterOutputStream(output) {
        var count = 0L
            private set

        override fun write(value: Int) {
            reserve(1)
            out.write(value)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            reserve(length)
            out.write(buffer, offset, length)
        }

        private fun reserve(length: Int) {
            require(length >= 0 && count <= MAX_WIRE_BYTES - length) { "Batch journal exceeds its wire limit." }
            count += length
        }
    }

    private class LimitedInput(input: InputStream) : FilterInputStream(input) {
        var count = 0L
            private set

        override fun read(): Int {
            val result = super.read()
            if (result >= 0) add(1)
            return result
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val request = minOf(length.toLong(), MAX_WIRE_BYTES - count + 1).toInt()
            val read = super.read(buffer, offset, request)
            if (read == 0) throw Malformed("A batch stream failed to make progress.")
            if (read > 0) add(read)
            return read
        }

        private fun add(length: Int) {
            if (count > MAX_WIRE_BYTES - length) throw Malformed("Batch journal exceeds its wire limit.")
            count += length
        }
    }
}
