package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.CancellationException

/** A portable Regular workspace owns its edits, leaving the receiving installation's named projects alone. */
internal data class RegularPortablePhotoRecipe(
    val document: EditDocument,
    val reset: EditDocument,
    val history: EditHistory,
    val precisionFormat: RegularPrecisionFormat?,
    val width: Int,
    val height: Int,
    val assignedSourceProfile: RegularWorkingProfile? = null
) {
    init {
        require(width in 1..65_535 && height in 1..65_535)
        require(history.undo.size <= HISTORY_LIMIT && history.redo.size <= HISTORY_LIMIT)
        require(assignedSourceProfile == null || (precisionFormat?.supportsWorkingProfile() == true &&
            PrecisionPng16.supportsStandardDimensions(width, height))) {
            "A portable source assignment requires a bounded 16-bit PNG or TIFF."
        }
    }

    fun precisionProof(sha: String, bytes: Long): RegularPrecisionSource.Identity? =
        precisionFormat?.let { format ->
            RegularPrecisionSource.Identity(sha, bytes, width, height, assignedSourceProfile).also {
                require(it.matchesFormat(format)) { "The original does not match the declared precision format." }
            }
        }

    fun nativeState(owner: String, original: Uri, contentRevision: Long,
        expectedPrecision: RegularPrecisionSource.Identity?): NativeRegularState {
        require(expectedPrecision?.assignedSourceProfile == assignedSourceProfile) {
            "The verified source assignment differs from the photo package."
        }
        return NativeRegularState(owner, owner, 0, contentRevision, original, document, document, document, reset, history,
            savedRef = null, precision = expectedPrecision,
            precisionFormat = precisionFormat ?: RegularPrecisionFormat.PNG16)
    }

    fun customArtworkIds(): List<String> = documents().flatMap { it.creative.stickers.asSequence() }
        .filter { it.artwork.pack == RegularCustomStickerStore.PACK_ID }
        .map(StickerOverlay::artworkSha256).distinct().sorted().toList()

    fun validateBundledArtwork(context: Context, checkActive: () -> Unit) {
        val references = documents().flatMap { it.creative.stickers.asSequence() }
            .filter { it.artwork.pack != RegularCustomStickerStore.PACK_ID }
            .map { it.artwork to it.artworkSha256 }.distinct().toList()
        if (references.isEmpty()) return
        val assets = RegularStickerLibrary.load(context, checkActive)
        for ((ref, sha) in references) {
            checkActive()
            if (assets.entry(ref)?.sha256 != sha) {
                throw IOException("A sticker used by this photo or its edit history is unavailable.")
            }
        }
    }

    class UnavailableBundledFont(font: TextFont, cause: Exception) : IOException(
        "${font.label} ${font.bundledVersion} could not be verified. " +
            "Use an app installation with the verified bundled font. " +
            "Your current edits are unchanged.", cause
    )

    fun verifyBundledFonts(verifyTypeface: (TextFont, Boolean, Boolean) -> Unit, checkActive: () -> Unit) {
        verifyPortableFonts(documents(), verifyTypeface, checkActive)
    }

    private fun documents() = sequenceOf(document, reset) + history.undo.asSequence() + history.redo.asSequence()

    fun encode(checkActive: () -> Unit): ByteArray {
        val recipes = documents().distinct().toList()
        val storage = ByteArrayOutputStream()
        DataOutputStream(storage).use { output ->
            if (assignedSourceProfile == null) {
                output.writeUTF(precisionFormat?.name ?: "RASTER")
            } else {
                output.writeUTF(if (precisionFormat == RegularPrecisionFormat.TIFF16) ASSIGNED_TIFF16_V1 else ASSIGNED_PNG16_V1)
                output.writeUTF(assignedSourceProfile.token)
            }
            output.writeInt(width)
            output.writeInt(height)
            output.writeInt(recipes.size)
            for (recipe in recipes) {
                checkActive()
                val text = EditDocumentCodec.encodeBounded(recipe)
                if (EditDocumentCodec.decode(text) != recipe) {
                    throw IOException("This edit cannot be represented exactly in a photo package.")
                }
                val bytes = text.toByteArray(Charsets.UTF_8)
                if (bytes.isEmpty() || bytes.size > RECIPE_BYTES || storage.size() + bytes.size + 4 > MAX_BYTES - 400) {
                    throw IOException("This photo's edit history exceeds the portable package budget.")
                }
                output.writeInt(bytes.size)
                output.write(bytes)
            }
            output.writeInt(recipes.indexOf(document))
            output.writeInt(recipes.indexOf(reset))
            for (states in listOf(history.undo, history.redo)) {
                output.writeInt(states.size)
                states.forEach { output.writeInt(recipes.indexOf(it)) }
            }
        }
        return storage.toByteArray().also { require(it.size in 1..MAX_BYTES) }
    }

    companion object {
        internal const val MAX_BYTES = 12 * 1024 * 1024
        private const val HISTORY_LIMIT = 40
        private const val RECIPE_BYTES = 2_000_000
        private const val ASSIGNED_PNG16_V1 = "PNG16_ASSIGNED_V1"
        private const val ASSIGNED_TIFF16_V1 = "TIFF16_ASSIGNED_V1"

        fun decode(bytes: ByteArray, checkActive: () -> Unit): RegularPortablePhotoRecipe {
            require(bytes.size in 1..MAX_BYTES)
            return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                val type = input.readUTF()
                val assigned = if (type == ASSIGNED_PNG16_V1 || type == ASSIGNED_TIFF16_V1) {
                    RegularWorkingProfile.fromToken(input.readUTF())
                        ?: throw IOException("Unsupported assigned source profile in a photo package.")
                } else null
                val format = when (type) {
                    "RASTER" -> null
                    ASSIGNED_PNG16_V1 -> RegularPrecisionFormat.PNG16
                    ASSIGNED_TIFF16_V1 -> RegularPrecisionFormat.TIFF16
                    else -> RegularPrecisionFormat.valueOf(type)
                }
                val width = input.readInt()
                val height = input.readInt()
                val count = input.readInt()
                require(count in 1..(2 + HISTORY_LIMIT * 2))
                val documents = ArrayList<EditDocument>(count)
                repeat(count) {
                    checkActive()
                    val length = input.readInt()
                    require(length in 1..minOf(RECIPE_BYTES, input.available()))
                    val raw = ByteArray(length).also(input::readFully)
                    val decoder = Charsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    val text = decoder.decode(ByteBuffer.wrap(raw)).toString()
                    val document = EditDocumentCodec.decode(text) ?: throw IOException("A photo edit record is incomplete.")
                    require(EditDocumentCodec.encodeBounded(document) == text && document !in documents) {
                        "Invalid or duplicate photo edit record."
                    }
                    documents.add(document)
                }
                val referenced = linkedSetOf<Int>()
                fun reference(): EditDocument {
                    val index = input.readInt()
                    require(index in documents.indices)
                    referenced.add(index)
                    return documents[index]
                }
                fun history(): List<EditDocument> {
                    val length = input.readInt()
                    require(length in 0..HISTORY_LIMIT)
                    return List(length) { reference() }
                }
                val recipe = RegularPortablePhotoRecipe(
                    reference(), reference(), EditHistory(history(), history()), format, width, height, assigned
                )
                require(referenced.toList() == documents.indices.toList() && input.read() == -1)
                recipe
            }
        }
    }
}

internal fun verifyPortableFonts(
    documents: Sequence<EditDocument>, verifyTypeface: (TextFont, Boolean, Boolean) -> Unit, checkActive: () -> Unit
) {
    val styles = documents.flatMap { it.creative.text.asSequence() }
        .filter { it.font.bundled }
        .map { Triple(it.font, it.bold, it.italic) }.distinct()
    for ((font, bold, italic) in styles) {
        checkActive()
        try {
            verifyTypeface(font, bold, italic)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw RegularPortablePhotoRecipe.UnavailableBundledFont(font, failure)
        }
    }
    checkActive()
}
