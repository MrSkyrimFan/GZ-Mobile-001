package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * User-created looks live in app-private preferences. Only grade parameters
 * are saved, never image files, URI paths, EXIF data, or account identifiers.
 */
object SavedLooks {
    private const val PREFS = "gzphotoeditor.saved_looks.v1"
    private const val LIMIT = 20
    internal const val NAME_LIMIT = RegularLookFile.MAX_NAME_LENGTH
    private val libraryRevision = MutableStateFlow(0L)
    internal val revisions = libraryRevision.asStateFlow()

    internal data class Snapshot(val revision: Long, val looks: List<Look>)

    @Synchronized
    internal fun snapshot(context: Context): Snapshot = Snapshot(libraryRevision.value, load(context))

    internal fun isCurrent(revision: Long): Boolean = libraryRevision.value == revision

    internal sealed interface SaveResult {
        data object Saved : SaveResult
        data object InvalidName : SaveResult
        data object Full : SaveResult
        data object Storage : SaveResult
        data object AmbiguousName : SaveResult
        data object Stale : SaveResult
        data class Conflict(val target: SaveTarget) : SaveResult
    }

    internal sealed interface SaveTarget {
        val name: String
    }

    private class StoredLook(override val name: String, val payload: String) : SaveTarget

    @Synchronized
    fun load(context: Context): List<Look> {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.mapNotNull { (name, payload) ->
            val encoded = payload as? String ?: return@mapNotNull null
            try {
                val data = JSONObject(encoded)
                val grade = ControlCatalog.all.fold(Grade()) { current, control ->
                    val raw = data.optDouble(control.name, 0.0).toFloat()
                    val value = if (raw.isFinite()) raw.coerceIn(control.min, control.max) else 0f
                    control.write(current, value)
                }
                var restored = grade
                for (channel in CurveChannel.entries) {
                    val array = data.optJSONArray("curve." + channel.name) ?: continue
                    if (array.length() != 5) continue
                    val values = (0..4).map { i -> array.optDouble(i, Double.NaN).toFloat() }
                    if (values.all { it.isFinite() && it in 0f..1f }) {
                        restored = CurveMath.put(restored, channel, CurvePoints(values))
                    }
                }
                Look(name, restored)
            } catch (_: Exception) {
                null
            }
        }.sortedBy { it.name.lowercase() }
    }

    /** Create a look or identify the exact existing record that requires confirmation. */
    @Synchronized
    internal fun save(context: Context, requestedName: String, grade: Grade): SaveResult {
        if (requestedName.length > NAME_LIMIT || requestedName.isBlank()) return SaveResult.InvalidName
        val name = RegularLookFile.normalizedName(requestedName)
        return try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val records = prefs.all
            val target = when {
                records.containsKey(requestedName) -> requestedName
                name == null -> return SaveResult.InvalidName
                records.containsKey(name) -> name
                else -> {
                    val key = RegularLookFile.nameKey(name)
                    val matches = records.keys.filter { RegularLookFile.nameKey(it) == key }
                    if (matches.size > 1) return SaveResult.AmbiguousName
                    matches.singleOrNull()
                }
            }
            if (target != null) {
                val previous = records[target] as? String ?: return SaveResult.Storage
                return SaveResult.Conflict(StoredLook(target, previous))
            }
            if (records.size >= LIMIT) return SaveResult.Full
            val newName = name ?: return SaveResult.InvalidName
            if (publish(prefs, newName, gradePayload(grade))) SaveResult.Saved else SaveResult.Storage
        } catch (_: Exception) {
            SaveResult.Storage
        }
    }

    @Synchronized
    internal fun replace(context: Context, target: SaveTarget, grade: Grade): SaveResult = try {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        when (target) {
            is StoredLook -> when {
                prefs.all[target.name] != target.payload -> SaveResult.Stale
                publish(prefs, target.name, gradePayload(grade), previous = target.payload) -> SaveResult.Saved
                else -> SaveResult.Storage
            }
        }
    } catch (_: Exception) {
        SaveResult.Storage
    }

    internal enum class Import { SAVED, INVALID_NAME, CONFLICT, FULL, STORAGE }

    /** Foreign data never replaces an existing saved look and does not apply a photo edit. */
    @Synchronized
    internal fun importNew(context: Context, requestedName: String, grade: Grade): Import {
        val name = RegularLookFile.normalizedName(requestedName) ?: return Import.INVALID_NAME
        val key = RegularLookFile.nameKey(name)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val records = prefs.all
        if (records.keys.any { RegularLookFile.nameKey(it) == key }) return Import.CONFLICT
        if (records.size >= LIMIT) return Import.FULL
        return if (publish(prefs, name, gradePayload(grade))) Import.SAVED else Import.STORAGE
    }

    private fun publish(prefs: SharedPreferences, name: String, payload: String, previous: String? = null): Boolean {
        fun commit(value: String?): Boolean = try {
            val editor = prefs.edit()
            if (value == null) editor.remove(name) else editor.putString(name, value)
            editor.commit()
        } catch (_: Exception) {
            false
        }

        if (commit(payload)) {
            libraryRevision.value += 1
            return true
        }
        // A failed disk write can still update the in-process preference value.
        commit(previous)
        return false
    }

    private fun gradePayload(grade: Grade): String {
        val data = JSONObject()
        for (control in ControlCatalog.all) data.put(control.name, control.read(grade).toDouble())
        for (channel in CurveChannel.entries) {
            val arr = JSONArray()
            CurveMath.get(grade, channel).values.forEach { arr.put(it.toDouble()) }
            data.put("curve." + channel.name, arr)
        }
        return data.toString()
    }

    @Synchronized
    fun remove(context: Context, name: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(name)) return
        prefs.edit().remove(name).apply()
        libraryRevision.value += 1
    }
}
