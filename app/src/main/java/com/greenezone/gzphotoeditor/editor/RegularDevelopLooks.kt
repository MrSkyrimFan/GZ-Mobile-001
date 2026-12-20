package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.system.ErrnoException
import com.greenezone.gzphotoeditor.editor.RegularCatalogAdjustments.Scope
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException

internal data class RegularDevelopLook(
    val name: String,
    val inputProfile: RegularWorkingProfile,
    val profileEdits: RegularProfileEdits,
    private val adjustments: EditDocument,
    private val extraScopes: Set<Scope> = defaultExtraScopes(adjustments),
    val raw: Boolean = false
) {
    init {
        require(extraScopes.all { it == Scope.DETAIL || (!raw && it == Scope.WHITE_BALANCE) })
        require(!raw || (inputProfile == RegularWorkingProfile.SRGB && profileEdits.isNeutral))
    }

    internal val hasExplicitNeutralScopes: Boolean get() = extraScopes != defaultExtraScopes(adjustments, raw)
    val scopes: List<Scope>
        get() = buildList {
            addAll(if (raw) rawLookScopes else RegularCatalogAdjustments.lookScopes)
            if (Scope.DETAIL in extraScopes) add(Scope.DETAIL)
            if (Scope.WHITE_BALANCE in extraScopes) add(Scope.WHITE_BALANCE)
        }

    fun matches(input: RegularWorkingProfile, target: EditDocument, targetRaw: Boolean = false): Boolean =
        raw == targetRaw && inputProfile == input && profileEdits == target.precisionProfile

    fun applyTo(
        target: EditDocument,
        scopes: Set<Scope> = this.scopes.toSet()
    ): EditDocument {
        val selected = scopes.intersect(this.scopes)
        return if (raw) RegularCatalogAdjustments.projectRawDevelop(adjustments, target, selected)
        else RegularCatalogAdjustments.projectDevelop(adjustments, target, selected)
    }

    internal fun recipe(): String {
        require(adjustments == applyTo(EditDocument()))
        return EditDocumentCodec.encode(adjustments)
    }

    companion object {
        private val rawLookScopes = listOf(Scope.LIGHT, Scope.RAW_TONE, Scope.COLOR, Scope.CURVES)

        fun defaultExtraScopes(document: EditDocument, raw: Boolean = false): Set<Scope> = buildSet {
            if (!document.precisionDetail.isNeutral) add(Scope.DETAIL)
            if (!raw && !document.precisionWhiteBalance.isNeutral) add(Scope.WHITE_BALANCE)
        }

        fun capture(
            name: String, input: RegularWorkingProfile, document: EditDocument,
            extraScopes: Set<Scope> = defaultExtraScopes(document), raw: Boolean = false
        ): RegularDevelopLook {
            val selected = (if (raw) rawLookScopes else RegularCatalogAdjustments.lookScopes).toSet() + extraScopes
            val adjustments = if (raw) RegularCatalogAdjustments.projectRawDevelop(document, EditDocument(), selected)
                else RegularCatalogAdjustments.projectDevelop(document, EditDocument(), selected)
            return RegularDevelopLook(name, input, document.precisionProfile, adjustments, extraScopes.toSet(), raw)
        }
    }
}

/** Bounded app-private Develop looks for managed SDR and RAW. Legacy Grade and portable looks use separate formats. */
internal object RegularDevelopLooks {
    private const val FILE = "regular-develop-looks.v1"
    private const val MAGIC = 0x475a444c
    private const val LEGACY_VERSION = 1
    private const val DETAIL_VERSION = 2
    private const val WHITE_BALANCE_VERSION = 3
    private const val EXPLICIT_SCOPES_VERSION = 4
    private const val RAW_LOOK_VERSION = 5
    private const val EXPANDED_RECIPE_VERSION = 6
    private const val INCLUDE_DETAIL = 1
    private const val INCLUDE_WHITE_BALANCE = 2
    private const val RAW_LOOK = 4
    private const val HEADER_BYTES = 8
    private const val DIGEST_BYTES = 32
    private const val MAX_RECORDS = 20
    private const val LEGACY_MAX_RECIPE_BYTES = 2304
    // A nonneutral Texture appends one comma and at most eleven signed bit digits.
    private const val DETAIL_MAX_RECIPE_BYTES = 2362
    // A canonical White Balance field and version can add up to 48 ASCII bytes.
    private const val WHITE_BALANCE_MAX_RECIPE_BYTES = DETAIL_MAX_RECIPE_BYTES + 48
    // The fixed recipe and Exposure value take at most 1,695 + 16 bytes.
    // Tone, Master curve, RGB curves, Saturation, Mixer, Detail and White Balance
    // add at most 195 + 55 + 125 + 33 + 214 + 62 + 47 bytes including their field names.
    private const val EXPANDED_MAX_RECIPE_BYTES = 2_442
    private const val LEGACY_MAX_FILE_BYTES = 49 * 1024
    // Modified UTF-8 uses at most three bytes per UTF-16 unit of the normalized name,
    // including each half of a surrogate pair. Count both UTF lengths, profiles and flags.
    private const val MAX_RECORD_OVERHEAD_BYTES =
        2 + 3 * RegularLookFile.MAX_NAME_LENGTH + 3 + 1 + 2
    private const val MAX_FILE_BYTES =
        HEADER_BYTES + DIGEST_BYTES + MAX_RECORDS * (EXPANDED_MAX_RECIPE_BYTES + MAX_RECORD_OVERHEAD_BYTES)
    private val lock = Mutex()

    internal val recoveryValidation = NamedProjectIdentity.PayloadValidation(MAX_FILE_BYTES.toLong()) { bytes ->
        try {
            validateRecoveryPayload(bytes)
            true
        } catch (_: IOException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: JSONException) {
            false
        }
    }

    sealed interface Result {
        data class Ready(val looks: List<RegularDevelopLook>) : Result
        data class Refused(val reason: String) : Result
    }

    suspend fun load(context: Context): Result = access(context) { _, current -> Result.Ready(current) }

    suspend fun save(
        context: Context, name: String, input: RegularWorkingProfile, document: EditDocument,
        stillOwned: suspend () -> Boolean
    ): Result = save(context, name, input, document, RegularDevelopLook.defaultExtraScopes(document), stillOwned)

    suspend fun save(
        context: Context, name: String, input: RegularWorkingProfile, document: EditDocument,
        extraScopes: Set<Scope>, stillOwned: suspend () -> Boolean
    ): Result = save(context, name, input, document, extraScopes, raw = false, stillOwned = stillOwned)

    suspend fun save(
        context: Context, name: String, input: RegularWorkingProfile, document: EditDocument,
        extraScopes: Set<Scope>, raw: Boolean, stillOwned: suspend () -> Boolean
    ): Result = access(context) { file, current ->
            val normalized = RegularLookFile.normalizedName(name)
                ?: return@access Result.Refused("Enter a look name up to 28 characters.")
            if (current.any { RegularLookFile.nameKey(it.name) == RegularLookFile.nameKey(normalized) }) {
                return@access Result.Refused("A Develop look already uses that name.")
            }
            if (current.size >= MAX_RECORDS) {
                return@access Result.Refused("Remove a Develop look before saving another.")
            }
            publish(file, current + RegularDevelopLook.capture(normalized, input, document, extraScopes, raw), stillOwned)
        }

    suspend fun remove(context: Context, look: RegularDevelopLook): Result = access(context) { file, current ->
        if (look !in current) return@access Result.Refused("The saved look changed. Reopen Develop looks.")
        publish(file, current - look)
    }

    private suspend fun access(
        context: Context, action: suspend (File, List<RegularDevelopLook>) -> Result
    ): Result = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                val file = File(context.filesDir, FILE)
                action(file, read(file))
            } catch (_: IOException) {
                Result.Refused("Develop looks could not be read or saved.")
            } catch (_: SecurityException) {
                Result.Refused("Develop looks storage is unavailable.")
            } catch (_: ErrnoException) {
                Result.Refused("Develop looks storage could not be verified.")
            } catch (_: IllegalArgumentException) {
                Result.Refused("The Develop look library could not be verified.")
            } catch (_: JSONException) {
                Result.Refused("The Develop look library could not be verified.")
            }
        }
    }

    private fun read(file: File): List<RegularDevelopLook> {
        val path = file.toPath()
        val backup = File(file.path + ".bak").toPath()
        for (candidate in listOf(path, backup)) {
            if (!Files.notExists(candidate, NOFOLLOW_LINKS) && !Files.isRegularFile(candidate, NOFOLLOW_LINKS)) {
                throw IOException("Develop look storage is not a regular file.")
            }
        }
        val published = NamedProjectIdentity.readPayload(file, recoveryValidation) { stream, size ->
            require(size >= HEADER_BYTES + DIGEST_BYTES)
            val bytes = ByteArray(size.toInt())
            val input = DataInputStream(stream)
            input.readFully(bytes)
            require(input.read() == -1)
            decode(bytes)
        }
        if (published != null) return published.content
        if (Files.notExists(path, NOFOLLOW_LINKS) && Files.notExists(backup, NOFOLLOW_LINKS)) return emptyList()
        throw IOException("The published Develop look library is invalid.")
    }

    private suspend fun publish(
        file: File, looks: List<RegularDevelopLook>, stillOwned: suspend () -> Boolean = { true }
    ): Result {
        val canonical = looks.sortedBy { RegularLookFile.nameKey(it.name) }
        val bytes = encode(canonical)
        require(decode(bytes) == canonical)
        val parent = requireNotNull(file.parentFile)
        val worker = currentCoroutineContext()
        if (!stillOwned()) return Result.Refused("The current photo changed. Open Develop looks again.")
        return withContext(NonCancellable) {
            worker.ensureActive()
            NamedProjectIdentity.publish(file, bytes, recoveryValidation) { target, expected, validation ->
                NamedProjectIdentity.verify(target, expected, validation)
                NativeWorkFiles.syncDirectory(parent)
            }
            Result.Ready(canonical)
        }
    }

    internal fun encode(looks: List<RegularDevelopLook>): ByteArray {
        require(looks.size <= MAX_RECORDS)
        require(looks.map { RegularLookFile.nameKey(it.name) }.distinct().size == looks.size)
        val legacyVersion = when {
            looks.any { it.raw } -> RAW_LOOK_VERSION
            looks.any { it.hasExplicitNeutralScopes } -> EXPLICIT_SCOPES_VERSION
            looks.any { Scope.WHITE_BALANCE in it.scopes } -> WHITE_BALANCE_VERSION
            looks.any { Scope.DETAIL in it.scopes } -> DETAIL_VERSION
            else -> LEGACY_VERSION
        }
        val recipes = looks.map(RegularDevelopLook::recipe)
        val legacyRecipeLimit = recipeLimit(legacyVersion)
        // Even 20 records at the largest old recipe limit fit: 8 + 32 + 20 * (2,410 + 92).
        val version = if (recipes.any { it.length > legacyRecipeLimit }) EXPANDED_RECIPE_VERSION else legacyVersion
        val recipeLimit = recipeLimit(version)
        val payload = ByteArrayOutputStream()
        DataOutputStream(payload).use { out ->
            out.writeInt(MAGIC)
            out.writeShort(version)
            out.writeShort(looks.size)
            for ((index, look) in looks.withIndex()) {
                require(RegularLookFile.normalizedName(look.name) == look.name)
                val recipe = recipes[index]
                require(recipe.length in 1..recipeLimit)
                out.writeUTF(look.name)
                out.writeByte(profileCode(look.inputProfile))
                out.writeByte(profileCode(look.profileEdits.assignedSource))
                out.writeByte(profileCode(look.profileEdits.convertedTo))
                if (version >= EXPLICIT_SCOPES_VERSION) {
                    val detail = if (Scope.DETAIL in look.scopes) INCLUDE_DETAIL else 0
                    val whiteBalance = if (Scope.WHITE_BALANCE in look.scopes) INCLUDE_WHITE_BALANCE else 0
                    val raw = if (look.raw) RAW_LOOK else 0
                    out.writeByte(detail or whiteBalance or raw)
                }
                out.writeUTF(recipe)
            }
        }
        val body = payload.toByteArray()
        require(body.size + DIGEST_BYTES <= fileLimit(version))
        return body + RegularLookFile.digest(body)
    }

    internal fun validateRecoveryPayload(bytes: ByteArray) {
        decode(bytes)
    }

    internal fun decode(bytes: ByteArray): List<RegularDevelopLook> {
        require(bytes.size in (HEADER_BYTES + DIGEST_BYTES)..MAX_FILE_BYTES)
        val body = bytes.copyOf(bytes.size - DIGEST_BYTES)
        require(MessageDigest.isEqual(RegularLookFile.digest(body), bytes.copyOfRange(body.size, bytes.size)))
        val looks = DataInputStream(ByteArrayInputStream(body)).use { input ->
            require(input.readInt() == MAGIC)
            val version = input.readUnsignedShort()
            val recipeLimit = recipeLimit(version)
            require(bytes.size <= fileLimit(version))
            val count = input.readUnsignedShort()
            require(count <= MAX_RECORDS)
            List(count) {
                val name = input.readUTF()
                require(RegularLookFile.normalizedName(name) == name)
                val original = requireNotNull(readProfile(input))
                val working = RegularProfileEdits(readProfile(input), readProfile(input))
                val flags = if (version >= EXPLICIT_SCOPES_VERSION) input.readUnsignedByte() else null
                val raw = flags != null && flags and RAW_LOOK != 0
                val extraScopes = flags?.let { wireFlags ->
                    val supported = INCLUDE_DETAIL or INCLUDE_WHITE_BALANCE or
                        (if (version >= RAW_LOOK_VERSION) RAW_LOOK else 0)
                    require(wireFlags and supported == wireFlags)
                    buildSet<Scope> {
                        if (wireFlags and INCLUDE_DETAIL != 0) add(Scope.DETAIL)
                        if (wireFlags and INCLUDE_WHITE_BALANCE != 0) add(Scope.WHITE_BALANCE)
                    }
                }
                val recipe = input.readUTF()
                require(recipe.length in 1..recipeLimit)
                val adjustments = requireNotNull(EditDocumentCodec.decode(recipe))
                RegularDevelopLook(name, original, working, adjustments,
                    extraScopes ?: RegularDevelopLook.defaultExtraScopes(adjustments, raw), raw)
            }.also { require(input.read() == -1) }
        }
        // The canonical version follows the fields actually carried by the library.
        require(encode(looks).contentEquals(bytes))
        return looks
    }

    private fun recipeLimit(version: Int): Int = when (version) {
        LEGACY_VERSION -> LEGACY_MAX_RECIPE_BYTES
        DETAIL_VERSION -> DETAIL_MAX_RECIPE_BYTES
        WHITE_BALANCE_VERSION, EXPLICIT_SCOPES_VERSION, RAW_LOOK_VERSION -> WHITE_BALANCE_MAX_RECIPE_BYTES
        EXPANDED_RECIPE_VERSION -> EXPANDED_MAX_RECIPE_BYTES
        else -> throw IOException("Unsupported Develop look version.")
    }

    private fun fileLimit(version: Int): Int =
        if (version == EXPANDED_RECIPE_VERSION) MAX_FILE_BYTES else LEGACY_MAX_FILE_BYTES

    private fun profileCode(profile: RegularWorkingProfile?): Int = when (profile) {
        null -> 0
        RegularWorkingProfile.SRGB -> 1
        RegularWorkingProfile.DISPLAY_P3 -> 2
    }

    private fun readProfile(input: DataInputStream): RegularWorkingProfile? = when (input.readUnsignedByte()) {
        0 -> null
        1 -> RegularWorkingProfile.SRGB
        2 -> RegularWorkingProfile.DISPLAY_P3
        else -> throw IOException("Unsupported Develop look profile.")
    }
}
