package com.greenezone.gzphotoeditor.editor

import androidx.core.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID

internal sealed interface ProActionLibraryEntry {
    val id: String
    val name: String

    data class Available(val action: ProEffectAction) : ProActionLibraryEntry {
        override val id: String get() = action.id
        override val name: String get() = action.name
    }

    data class Unavailable(
        override val id: String, override val name: String, val reason: String
    ) : ProActionLibraryEntry
}

/** Individual durable records keep unavailable action versions intact. */
internal class ProActionLibrary(private val storage: File) {
    private val directory = File(storage, "pro-actions-v1")

    fun read(): List<ProActionLibraryEntry> = synchronized(lock) { readLocked() }

    fun save(name: String, pattern: ProActionPattern): ProEffectAction = synchronized(lock) {
        val normalized = ProEffectAction.actionName(name) ?: throw IOException("Enter an action name with 1–42 characters.")
        val entries = readLocked()
        if (entries.size >= MAX_ACTIONS) throw IOException("The saved action library is full.")
        if (entries.any { ProEffectAction.nameKey(it.name) == ProEffectAction.nameKey(normalized) }) {
            throw IOException("An action already uses that name.")
        }
        val id = UUID.randomUUID().toString()
        val base = record(id)
        if (entries.any { it.id == id } || base.exists()) throw IOException("Could not assign a new action identity.")
        NativeWorkFiles.mkdir(directory)
        if (!Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("The saved action folder is unavailable.")
        }
        val action = ProEffectAction(id, normalized, pattern)
        val bytes = ProActionCodec.encode(action).toString().toByteArray(Charsets.UTF_8)
        NamedProjectIdentity.publish(base, bytes, MAX_RECORD_BYTES)
        action
    }

    fun delete(expected: ProEffectAction): Boolean = synchronized(lock) {
        val known = readLocked().filterIsInstance<ProActionLibraryEntry.Available>()
            .firstOrNull { it.id == expected.id }?.action
        if (known != expected) return@synchronized false
        val base = record(expected.id)
        AtomicFile(base).delete()
        !base.exists() && !File(base.path + ".bak").exists() && !File(base.path + ".new").exists()
    }

    private fun readLocked(): List<ProActionLibraryEntry> {
        if (!directory.exists()) return emptyList()
        if (!Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("The saved action folder is unavailable.")
        }
        val candidates = directory.listFiles() ?: throw IOException("The saved action folder could not be read.")
        val ids = candidates.mapNotNull { entry ->
            val id = entry.name.substringBefore('.')
            id.takeIf { ProMath.validId(it) && entry.name.substringAfter('.', "") in durableNames }
        }.distinct()
        if (ids.size > MAX_ACTIONS) throw IOException("The saved action folder exceeds its record limit.")
        return ids.map(::load).sortedWith(compareBy<ProActionLibraryEntry> { ProEffectAction.nameKey(it.name) }.thenBy { it.id })
    }

    private fun load(id: String): ProActionLibraryEntry {
        val base = record(id)
        var name = "Unavailable action"
        return try {
            val paths = listOf(base, File(base.path + ".bak"), File(base.path + ".new"))
            if (paths.any { it.exists() && !NativeWorkFiles.regular(it) }) throw IOException("The action path is unavailable.")
            NamedProjectIdentity.recoverPublication(base, MAX_RECORD_BYTES)
            val actual = AtomicFile(base).openRead().use { input ->
                val size = input.channel.size()
                if (size !in 2L..MAX_RECORD_BYTES) throw IOException("The saved action exceeds its bound.")
                val bytes = ByteArray(size.toInt())
                DataInputStream(input).readFully(bytes)
                if (input.read() != -1) throw IOException("The action changed while reading.")
                JSONObject(Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString())
            }
            val named = actual.opt("name") as? String
            if (named != null) name = ProEffectAction.actionName(named) ?: name
            ProActionLibraryEntry.Available(ProActionCodec.decode(actual, id))
        } catch (unsupported: UnsupportedProAction) {
            ProActionLibraryEntry.Unavailable(id, name, unsupported.message.orEmpty())
        } catch (_: Exception) {
            ProActionLibraryEntry.Unavailable(id, name, "The stored action could not be verified.")
        }
    }

    private fun record(id: String): File = File(directory, "$id.json")

    companion object {
        const val MAX_ACTIONS = 64
        private const val MAX_RECORD_BYTES = 16L * 1024
        private val lock = Any()
        private val durableNames = setOf("json", "json.bak", "json.new", "json.save-pending",
            "json.save-pending.bak", "json.save-pending.new", "json.save-previous",
            "json.save-previous.bak", "json.save-previous.new")
    }
}

private class UnsupportedProAction(message: String) : IOException(message)

internal object ProActionCodec {
    private const val RANGED_SHADOW_VERSION = 12
    private const val PASS_THROUGH_OPACITY_VERSION = 13
    private const val PHOTO_VISIBILITY_VERSION = 14
    private const val GROUP_VISIBILITY_VERSION = 15
    private const val GROUP_APPEARANCE_VERSION = 16
    private const val PHOTO_BLEND_OPACITY_VERSION = 17

    fun encode(action: ProEffectAction): JSONObject {
        val pattern = action.pattern
        val version = when (pattern) {
            is ProPhotoBlendOpacityActionPattern -> PHOTO_BLEND_OPACITY_VERSION
            is ProGroupAppearanceActionPattern -> GROUP_APPEARANCE_VERSION
            is ProGroupVisibilityActionPattern -> GROUP_VISIBILITY_VERSION
            is ProPhotoVisibilityActionPattern -> PHOTO_VISIBILITY_VERSION
            is ProPhotoAppearanceActionPattern -> 10
            is ProPhotoBlendActionPattern -> 9
            is ProPhotoOpacityActionPattern -> 5
            is ProGroupOpacityActionPattern ->
                if (pattern.compositing == ProGroupCompositing.ISOLATED) 4 else PASS_THROUGH_OPACITY_VERSION
            is ProEffectActionPattern -> when {
                pattern.hasRangedShadow -> RANGED_SHADOW_VERSION
                pattern.hasGroupStroke -> 11
                pattern.hasGroupBevel -> 8
                pattern.hasTintedShadow -> 7
                pattern.hasGroupShadow -> 6
                pattern.scope == ProEffectScope.GROUP_OUTPUT -> 3
                pattern.hasBrightnessRanges -> 2
                else -> 1
            }
        }
        val steps = JSONArray()
        when (pattern) {
            is ProPhotoBlendOpacityActionPattern ->
                steps.put(blendStep(pattern.blend)).put(photoOpacityStep(pattern.opacity))
            is ProGroupAppearanceActionPattern ->
                steps.put(JSONObject().put("type", "setIsolatedGroupOpacity").put("opacityBits", pattern.opacity.toRawBits()))
                    .put(effectsStep(pattern.effects))
            is ProGroupVisibilityActionPattern ->
                steps.put(JSONObject().put("type", "setGroupVisibility").put("visible", pattern.visible))
            is ProPhotoVisibilityActionPattern ->
                steps.put(JSONObject().put("type", "setPhotoVisibility").put("visible", pattern.visible))
            is ProPhotoAppearanceActionPattern -> steps.put(blendStep(pattern.blend)).put(photoOpacityStep(pattern.opacity))
                .put(effectsStep(pattern.effects))
            is ProPhotoBlendActionPattern -> steps.put(blendStep(pattern.blend))
            is ProPhotoOpacityActionPattern -> steps.put(photoOpacityStep(pattern.opacity))
            is ProGroupOpacityActionPattern -> steps.put(JSONObject().put("type",
                if (pattern.compositing == ProGroupCompositing.ISOLATED) "setIsolatedGroupOpacity" else "setPassThroughGroupOpacity")
                .put("opacityBits", pattern.opacity.toRawBits()))
            is ProEffectActionPattern -> steps.put(effectsStep(pattern))
        }
        return JSONObject().put("version", version).put("id", action.id).put("name", action.name).put("steps", steps)
    }

    private fun blendStep(blend: ProBlend): JSONObject = JSONObject().put("type", "setPhotoBlendMode").put("blend", blend.name)

    private fun photoOpacityStep(opacity: Float): JSONObject =
        JSONObject().put("type", "setPhotoOpacity").put("opacityBits", opacity.toRawBits())

    private fun effectsStep(pattern: ProEffectActionPattern): JSONObject = JSONObject().put("type", "replaceOrderedEffects")
        .put("scope", pattern.scope.name)
        .put("effects", JSONArray(pattern.effects.map { effect ->
            JSONObject().put("kind", effect.kind.name).put("amountBits", effect.amount.toRawBits())
                .put("strength", effect.strength).put("enabled", effect.enabled)
                .apply {
                    effect.shadowSoftness?.let { put("shadowSoftness", it) }
                    effect.bevelLight?.let { put("bevelLight", it.name) }
                    effect.strokeColor?.let { put("strokeColor", it.name) }
                    if (effect.shadowColor != ProGroupStrokeColor.BLACK) put("shadowColor", effect.shadowColor.name)
                    effect.brightnessRange?.let { range ->
                        put("range", JSONObject().put("channel", range.channel.name)
                            .put("minimum", range.minimum).put("maximum", range.maximum)
                            .put("softness", range.softness))
                    }
                }
        }))

    fun decode(record: JSONObject, expectedId: String): ProEffectAction = decode(record, expectedId, 1)

    private fun decode(record: JSONObject, expectedId: String, stepNumber: Int): ProEffectAction {
        val version = record.exactInt("version")
        if (version !in 1..PHOTO_BLEND_OPACITY_VERSION) {
            throw UnsupportedProAction("This saved action uses a newer or unsupported version.")
        }
        record.exactFields("version", "id", "name", "steps")
        val id = record.get("id") as? String ?: throw IOException("Invalid saved action ID.")
        val name = record.get("name") as? String ?: throw IOException("Invalid saved action name.")
        if (id != expectedId) throw IOException("The saved action identity does not match its record.")
        val steps = record.getJSONArray("steps")
        if (version == PHOTO_BLEND_OPACITY_VERSION) {
            if (steps.length() != 2) throw UnsupportedProAction("This blend and opacity action needs two ordered steps.")
            fun component(index: Int, wireVersion: Int): ProActionPattern = decode(
                JSONObject().put("version", wireVersion).put("id", id).put("name", name)
                    .put("steps", JSONArray().put(steps.getJSONObject(index))), id, index + 1).pattern
            val blend = component(0, 9) as ProPhotoBlendActionPattern
            val opacity = component(1, 5) as ProPhotoOpacityActionPattern
            return ProEffectAction(id, name, ProPhotoBlendOpacityActionPattern(blend.blend, opacity.opacity))
        }
        if (version == GROUP_APPEARANCE_VERSION) {
            if (steps.length() != 2) throw UnsupportedProAction("This group appearance action needs two ordered steps.")
            fun component(index: Int, wireVersion: Int): ProActionPattern = decode(
                JSONObject().put("version", wireVersion).put("id", id).put("name", name)
                    .put("steps", JSONArray().put(steps.getJSONObject(index))), id, index + 1).pattern
            val opacity = component(0, 4) as ProGroupOpacityActionPattern
            val effectList = steps.getJSONObject(1).componentEffects(2)
            if (effectList.length() !in 1..ProEffectStack.MAX_EFFECTS) throw IOException("Invalid action effect count.")
            val rows = List(effectList.length()) { effectList.getJSONObject(it) }
            val effectsVersion = when {
                rows.any { it.has("shadowSoftness") && it.has("range") } -> RANGED_SHADOW_VERSION
                rows.any { it.has("strokeColor") } -> 11
                rows.any { it.has("bevelLight") } -> 8
                rows.any { it.has("shadowColor") } -> 7
                rows.any { it.has("shadowSoftness") } -> 6
                else -> 3
            }
            val effects = component(1, effectsVersion) as ProEffectActionPattern
            return ProEffectAction(id, name, ProGroupAppearanceActionPattern(opacity.opacity, effects))
        }
        if (version == 10) {
            if (steps.length() != 3) throw UnsupportedProAction("This appearance action needs three ordered steps.")
            fun component(index: Int, wireVersion: Int): ProActionPattern = decode(
                JSONObject().put("version", wireVersion).put("id", id).put("name", name)
                    .put("steps", JSONArray().put(steps.getJSONObject(index))), id, index + 1).pattern
            val blend = component(0, 9) as ProPhotoBlendActionPattern
            val opacity = component(1, 5) as ProPhotoOpacityActionPattern
            val effectList = steps.getJSONObject(2).componentEffects(3)
            val hasRanges = (0 until effectList.length()).any { effectList.getJSONObject(it).has("range") }
            val effects = component(2, if (hasRanges) 2 else 1) as ProEffectActionPattern
            return ProEffectAction(id, name, ProPhotoAppearanceActionPattern(blend.blend, opacity.opacity, effects))
        }
        if (steps.length() != 1) throw UnsupportedProAction("This saved action contains an unsupported step sequence.")
        val step = steps.getJSONObject(0)
        if (version == GROUP_VISIBILITY_VERSION) {
            if (step.opt("type") != "setGroupVisibility") {
                throw unsupportedStep(stepNumber, "Group visibility", "This saved action contains an unsupported step.")
            }
            step.exactFields("type", "visible")
            val visible = step.get("visible") as? Boolean ?: throw IOException("Invalid action visibility.")
            return ProEffectAction(id, name, ProGroupVisibilityActionPattern(visible))
        }
        if (version == PHOTO_VISIBILITY_VERSION) {
            if (step.opt("type") != "setPhotoVisibility") {
                throw unsupportedStep(stepNumber, "Photo visibility", "This saved action contains an unsupported step.")
            }
            step.exactFields("type", "visible")
            val visible = step.get("visible") as? Boolean ?: throw IOException("Invalid action visibility.")
            return ProEffectAction(id, name, ProPhotoVisibilityActionPattern(visible))
        }
        if (version == 9) {
            if (step.opt("type") != "setPhotoBlendMode") {
                throw unsupportedStep(stepNumber, "Photo blend", "This saved action contains an unsupported step.")
            }
            step.exactFields("type", "blend")
            val blend = ProBlend.entries.firstOrNull { it.name == step.opt("blend") }
                ?: throw unsupportedStep(stepNumber, "Photo blend", "This saved action uses an unsupported blend mode.")
            return ProEffectAction(id, name, ProPhotoBlendActionPattern(blend))
        }
        if (version == 4 || version == 5 || version == PASS_THROUGH_OPACITY_VERSION) {
            val expectedType = when (version) {
                4 -> "setIsolatedGroupOpacity"
                5 -> "setPhotoOpacity"
                else -> "setPassThroughGroupOpacity"
            }
            if (step.opt("type") != expectedType) {
                val operation = when (version) {
                    4 -> "Isolated group opacity"
                    5 -> "Photo opacity"
                    else -> "Pass through group opacity"
                }
                throw unsupportedStep(stepNumber, operation, "This saved action contains an unsupported step.")
            }
            step.exactFields("type", "opacityBits")
            val opacity = Float.fromBits(step.exactInt("opacityBits"))
            val pattern = when (version) {
                4 -> ProGroupOpacityActionPattern(opacity)
                5 -> ProPhotoOpacityActionPattern(opacity)
                else -> ProGroupOpacityActionPattern(opacity, ProGroupCompositing.PASS_THROUGH)
            }
            return ProEffectAction(id, name, pattern)
        }
        if (step.opt("type") != "replaceOrderedEffects") {
            throw unsupportedStep(stepNumber, "Ordered effects", "This saved action contains an unsupported step.")
        }
        step.exactFields("type", "scope", "effects")
        val scope = if (version == 3 || version >= 6) {
            if (step.opt("scope") != ProEffectScope.GROUP_OUTPUT.name) {
                throw unsupportedStep(stepNumber, "Ordered effects", "This saved action needs an isolated group effect scope.")
            }
            ProEffectScope.GROUP_OUTPUT
        } else {
            ProEffectScope.entries.firstOrNull {
                it.name == step.opt("scope") && (it == ProEffectScope.LAYER_CONTENT || it == ProEffectScope.ADJUSTMENT_LAYER)
            } ?: throw unsupportedStep(stepNumber, "Ordered effects", "This saved action uses an unsupported layer type.")
        }
        val effects = step.getJSONArray("effects")
        if (effects.length() !in 1..ProEffectStack.MAX_EFFECTS) throw IOException("Invalid action effect count.")
        val pattern = ProEffectActionPattern(scope, List(effects.length()) { index ->
            val row = effects.getJSONObject(index)
            val fields = arrayOf("kind", "amountBits", "strength", "enabled")
            val shadow = if (version >= 6 && row.has("shadowSoftness")) row.exactInt("shadowSoftness") else null
            val color = if (version >= 7 && row.has("shadowColor")) {
                val value = row.get("shadowColor") as? String ?: throw IOException("Invalid saved shadow color.")
                ProGroupStrokeColor.entries.firstOrNull { it.name == value && it != ProGroupStrokeColor.BLACK }
                    ?: throw IOException("Invalid saved shadow color.")
            } else ProGroupStrokeColor.BLACK
            val range = if (version >= 2 && row.has("range")) {
                row.getJSONObject("range").readRange(stepNumber, index + 1)
            } else null
            if (shadow != null && range != null && version < RANGED_SHADOW_VERSION) {
                throw unsupportedStep(stepNumber, "Ordered effects",
                    "This saved action version does not support Offset shadow ranges.", index + 1)
            }
            val bevel = if (version >= 8 && row.has("bevelLight")) {
                ProGroupBevelLight.entries.firstOrNull { it.name == row.opt("bevelLight") }
                    ?: throw IOException("Invalid saved bevel light.")
            } else null
            val stroke = if (version >= 11 && row.has("strokeColor")) {
                ProGroupStrokeColor.entries.firstOrNull { it.name == row.opt("strokeColor") }
                    ?: throw IOException("Invalid saved stroke color.")
            } else null
            row.exactFields(*fields, *listOfNotNull("range".takeIf { range != null },
                "shadowSoftness".takeIf { shadow != null }, "bevelLight".takeIf { bevel != null },
                "shadowColor".takeIf { color != ProGroupStrokeColor.BLACK },
                "strokeColor".takeIf { stroke != null }).toTypedArray())
            val kind = ProPixelEffect.entries.firstOrNull {
                it.name == row.opt("kind") &&
                    ((it == ProPixelEffect.NONE) == (shadow != null || bevel != null || stroke != null))
            } ?: throw unsupportedStep(stepNumber, "Ordered effects",
                "This saved action references an unsupported effect.", index + 1)
            if (scope == ProEffectScope.GROUP_OUTPUT && shadow == null && bevel == null && stroke == null &&
                !kind.supportsIsolatedGroupOutput()) {
                throw unsupportedStep(stepNumber, "Ordered effects",
                    "This saved group action references an unsupported point effect.", index + 1)
            }
            val bits = row.exactInt("amountBits")
            val amount = Float.fromBits(bits)
            val strength = row.exactInt("strength")
            val enabled = row.get("enabled") as? Boolean ?: throw IOException("Invalid action enable state.")
            if (bits < 0 || amount !in 0f..1f || strength !in 0..255) throw IOException("Invalid action effect settings.")
            ProPortableEffect(kind, amount, strength, enabled, range, shadow, color, bevel, stroke)
        })
        if (version == 2 && !pattern.hasBrightnessRanges) throw IOException("This action version requires an effect range.")
        if (version == 6 && !pattern.hasGroupShadow) throw IOException("This action version requires a group shadow.")
        if (version == 7 && !pattern.hasTintedShadow) throw IOException("This action version requires a tinted group shadow.")
        if (version == 8 && !pattern.hasGroupBevel) throw IOException("This action version requires a group bevel.")
        if (version == 11 && !pattern.hasGroupStroke) throw IOException("This action version requires a group stroke.")
        if (version == RANGED_SHADOW_VERSION && !pattern.hasRangedShadow) {
            throw IOException("This action version requires an Offset shadow range.")
        }
        return ProEffectAction(id, name, pattern)
    }

    private fun JSONObject.readRange(stepNumber: Int, effectNumber: Int): ProEffectBrightnessRange {
        exactFields("channel", "minimum", "maximum", "softness")
        val channel = ProEffectRangeChannel.entries.firstOrNull { it.name == opt("channel") }
            ?: throw unsupportedStep(stepNumber, "Ordered effects",
                "This saved action uses an unsupported effect range channel.", effectNumber)
        return ProEffectBrightnessRange(exactInt("minimum"), exactInt("maximum"), exactInt("softness"), channel)
    }

    /** A known composite checks its operation before inspecting the effect version fields. */
    private fun JSONObject.componentEffects(stepNumber: Int): JSONArray {
        val type = opt("type")
        if (type is String && type != "replaceOrderedEffects") {
            throw unsupportedStep(stepNumber, "Ordered effects", "This saved action contains an unsupported step.")
        }
        return getJSONArray("effects")
    }

    private fun unsupportedStep(
        stepNumber: Int, operation: String, message: String, effectNumber: Int? = null
    ): UnsupportedProAction {
        val effect = effectNumber?.let { " · Effect $it" }.orEmpty()
        return UnsupportedProAction("Step $stepNumber · $operation$effect: $message")
    }

    private fun JSONObject.exactFields(vararg expected: String) {
        if (keys().asSequence().toSet() != expected.toSet()) throw IOException("Unexpected saved action fields.")
    }

    private fun JSONObject.exactInt(field: String): Int = when (val value = get(field)) {
        is Int -> value
        is Long -> value.toInt().also { if (it.toLong() != value) throw IOException("Invalid action integer.") }
        else -> throw IOException("Invalid action integer.")
    }
}
