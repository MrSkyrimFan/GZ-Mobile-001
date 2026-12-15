package com.greenezone.gzphotoeditor.editor

import android.net.Uri
import java.io.File
import java.util.IdentityHashMap
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Versioned custody metadata wraps unchanged Regular and Pro native record codecs. */
internal class NativeWorkCodec(
    private val files: NativeWorkFiles,
    private val checkBudget: () -> Unit = {}
) {
    private val encodedRegular = IdentityHashMap<EditDocument, NativeRevisionRef>()
    private val encodedPro = IdentityHashMap<ProDocument, NativeRevisionRef>()
    private val decodedRegular = mutableMapOf<String, EditDocument>()
    private val decodedPro = mutableMapOf<String, ProDocument>()
    private val keptRecords = linkedSetOf<String>()
    private val keptDerivatives = linkedSetOf<String>()

    fun encode(state: NativeWorkState): NativeWorkPrepared {
        require(state.id.length in 1..MAX_KEY && state.activeExists())
        val layered = state.link?.isLayeredPrecision == true
        val tiff = !layered && usesTiffSource(state)
        val linkedProfileEdit = !tiff && usesLinkedProfileEdit(state)
        val profiled = layered || tiff || linkedProfileEdit
        val version = if (layered) {
            layeredTopologyVersion(state) ?: layeredApertureVersion(state) ?: when {
                usesLayeredDetail(state) -> LAYERED_DETAIL_LINK_VERSION
                usesLargerLayeredGraph(state) -> LAYERED_EXTENDED_LINK_VERSION
                linkedProfileEdit -> LAYERED_CONVERTED_LINK_VERSION
                else -> LAYERED_PRECISION_LINK_VERSION
            }
        } else if (tiff) TIFF_LINK_VERSION else if (profiled) PROFILED_PNG_LINK_VERSION else when (state.regular?.takeIf { it.precision != null }?.precisionFormat) {
            null -> VERSION
            RegularPrecisionFormat.PNG16 -> when {
                linkedPrecisionOriginals(state).any { it.hasManagedProfile } ->
                    if (state.link?.precisionProfile == RegularWorkingProfile.SRGB) MANAGED_SRGB_PRECISION_LINK_VERSION
                    else MANAGED_P3_PRECISION_LINK_VERSION
                state.link?.precisionProfile == RegularWorkingProfile.SRGB -> SRGB_PRECISION_LINK_VERSION
                state.link != null -> DISPLAY_P3_PRECISION_LINK_VERSION
                state.regular?.precision?.assignedSourceProfile != null -> ASSIGNED_PNG_PRECISION_VERSION
                else -> PNG_PRECISION_VERSION
            }
            RegularPrecisionFormat.DNG -> DNG_PRECISION_VERSION
            RegularPrecisionFormat.TIFF16 -> if (state.regular?.precision?.assignedSourceProfile != null)
                ASSIGNED_TIFF_PRECISION_VERSION else TIFF_PRECISION_VERSION
            RegularPrecisionFormat.HDR_FLOAT -> HDR_FLOAT_VERSION
            RegularPrecisionFormat.FOCUS_FLOAT -> FOCUS_FLOAT_VERSION
            RegularPrecisionFormat.PANORAMA_FLOAT -> PANORAMA_FLOAT_VERSION
            RegularPrecisionFormat.NIKON_D1H_NEF -> NIKON_D1H_NEF_VERSION
            RegularPrecisionFormat.NIKON_D2H_NEF -> NIKON_D2H_NEF_VERSION
            RegularPrecisionFormat.CANON_350D_CR2 -> CANON_350D_CR2_VERSION
            RegularPrecisionFormat.CANON_450D_CR2 -> CANON_450D_CR2_VERSION
            RegularPrecisionFormat.CANON_400D_CR2 -> CANON_400D_CR2_VERSION
            RegularPrecisionFormat.CANON_40D_CR2 -> CANON_40D_CR2_VERSION
            RegularPrecisionFormat.REC2020_PQ_PNG16 -> REC2020_PQ_PNG16_VERSION
            RegularPrecisionFormat.CANON_30D_CR2 -> CANON_30D_CR2_VERSION
            RegularPrecisionFormat.CANON_1000D_CR2 -> CANON_1000D_CR2_VERSION
            RegularPrecisionFormat.CANON_20D_CR2 -> CANON_20D_CR2_VERSION
            RegularPrecisionFormat.SONY_A7S_III_ARW -> SONY_A7S_III_ARW_VERSION
            RegularPrecisionFormat.CANON_500D_CR2 -> CANON_500D_CR2_VERSION
        }
        val precisionProfile = if (profiled) state.link?.precisionProfile else linkedPngProfile(version)
        state.regular?.let(::validateWorkingProfileUse)
        if (profiled && precisionProfile == null) {
            require(state.mode == NativeWorkMode.PRO && state.regular == null && state.link == null)
        } else if (version != VERSION) {
            if (layered) verifyLayeredPrecisionLink(state, requireNotNull(precisionProfile))
            else if (precisionProfile != null) verifyPrecisionLink(state, precisionProfile,
                if (profiled) null else managedPngLink(version), originalFormat(tiff))
            else require(state.link == null)
            if (version in HDR_FLOAT_VERSION..PANORAMA_FLOAT_VERSION || version == REC2020_PQ_PNG16_VERSION) {
                require(state.mode == NativeWorkMode.REGULAR && state.pro == null)
            }
            validatePrecisionRegular(requireNotNull(state.regular))
        }
        if (precisionProfile == null) {
            require(state.link?.precisionProfile == null && state.link?.derivative?.precisionPng16 == null)
        }
        val regularState = state.regular?.let(::encodeRegularState)
        val normalizedView = state.pro?.let { pro ->
            pro.settledContext?.let { normalizeProView(pro, it) }
        }
        // Keep the first-install diagnostic out of the manifest and its canonical state.
        val durablePro = state.pro?.let { pro ->
            if (normalizedView == null) pro
            else pro.copy(settledContext = normalizedView.copy(selectionUnavailable = false))
        }
        val proState = durablePro?.let(::encodeProState)
        val link = state.link?.let { current ->
            val originRegular = current.regularOrigin ?: state.regular?.let { regular(it.document) }
            val originPro = current.proOrigin ?: current.derivative?.parent
                ?: state.pro?.let { pro(it.document) }
            current.copy(regularOrigin = originRegular, proOrigin = originPro)
        }
        val json = JSONObject().put("version", version)
            .put("id", state.id).put("mode", state.mode.name)
        regularState?.let { json.put("regular", it) }
        proState?.let { json.put("pro", it) }
        link?.let { json.put("link", encodeLink(it, profiled)) }
        // Reading a Pro ref retains its finishes; isolate detection from legacy collection.
        if (NativeWorkCodec(files, checkBudget).usesLayeredAssignment(state)) {
            require(layered && isLayeredLinkVersion(version))
            link?.proOrigin?.let(::pro)
            json.put("version", LAYERED_ASSIGNED_LINK_VERSION).put(LAYERED_BASE_VERSION, version)
        }
        json.put("records", JSONArray(keptRecords.toList()))
        json.put("derivatives", JSONArray(keptDerivatives.toList()))
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        val ref = NativeManifestRef(NativeWorkFiles.digest(bytes))
        files.put(files.manifest(ref.sha), bytes, NativeWorkFiles.MAX_INDEX_BYTES)
        return NativeWorkPrepared(ref, state.copy(pro = durablePro, link = link),
            proSelectionUnavailable = normalizedView?.selectionUnavailable == true)
    }

    fun open(ref: NativeManifestRef): JSONObject {
        val file = files.manifest(ref.sha)
        if (!NativeWorkFiles.regular(file)) throw NativeWorkUnavailable()
        return JSONObject(String(files.read(file, file.length(), NativeWorkFiles.MAX_INDEX_BYTES), Charsets.UTF_8))
            .also { state ->
                val regular = state.optJSONObject("regular")
                val precision = regular?.optJSONObject(PRECISION_SOURCE)
                val version = admissionVersion(state)
                val profiled = separatesSourceProfile(version)
                require(profiled || state.optJSONObject("link")?.has(LINK_SOURCE_PROFILE) != true)
                require(version == ASSIGNED_PNG_PRECISION_VERSION || version == ASSIGNED_TIFF_PRECISION_VERSION ||
                    managedPngLink(version) || profiled || precision?.has(ASSIGNED_SOURCE_PROFILE) != true)
                when (version) {
                    VERSION -> require(regular?.has(PRECISION_SOURCE) != true)
                    PNG_PRECISION_VERSION -> require(precision != null &&
                        !precision.has(PRECISION_FORMAT) && !state.has("link"))
                    DISPLAY_P3_PRECISION_LINK_VERSION, SRGB_PRECISION_LINK_VERSION -> {
                        require(precision != null && state.has("pro") && state.has("link"))
                        ProPrecisionBridge.decodeIdentity(precision, requireNotNull(linkedPngProfile(version)))
                    }
                    MANAGED_P3_PRECISION_LINK_VERSION, MANAGED_SRGB_PRECISION_LINK_VERSION,
                    PROFILED_PNG_LINK_VERSION, TIFF_LINK_VERSION -> {
                        require(state.has("pro"))
                        if (profiled && regular == null) {
                            require(state.getString("mode") == NativeWorkMode.PRO.name && !state.has("link"))
                        } else {
                            require(precision != null && state.has("link"))
                            val link = state.getJSONObject("link")
                            val tiffOriginal = version == TIFF_LINK_VERSION && !link.has("derivative")
                            if (profiled) {
                                val original = originalProfile(link)
                                link.optJSONObject("derivative")?.let {
                                    decodePrecisionDerivative(it, original, independentProfile = true)
                                }
                            }
                            val fields = setOf("sha256", "bytes", "width", "height")
                            val assigned = if (precision.has(ASSIGNED_SOURCE_PROFILE)) fields + ASSIGNED_SOURCE_PROFILE else fields
                            val expected = if (tiffOriginal) {
                                require(precision.opt(PRECISION_FORMAT) == RegularPrecisionFormat.TIFF16.name)
                                assigned + PRECISION_FORMAT
                            } else assigned
                            require(precision.keys().asSequence().toSet() == expected)
                            decodeRegularPrecisionSource(precision)
                        }
                    }
                    LAYERED_PRECISION_LINK_VERSION, LAYERED_CONVERTED_LINK_VERSION,
                    LAYERED_EXTENDED_LINK_VERSION, LAYERED_DETAIL_LINK_VERSION,
                    LAYERED_MASK_LINK_VERSION, LAYERED_FEATHER_LINK_VERSION, LAYERED_OWNED_MASK_LINK_VERSION,
                    LAYERED_ISOLATED_GROUP_LINK_VERSION, LAYERED_GROUP_MASK_LINK_VERSION,
                    LAYERED_NESTED_GROUP_LINK_VERSION, LAYERED_CLIP_LINK_VERSION, LAYERED_GROUP_CLIP_LINK_VERSION -> {
                        require(precision != null && state.has("pro") && state.has("link"))
                        require(precision.keys().asSequence().toSet() == setOf("sha256", "bytes", "width", "height"))
                        decodeRegularPrecisionSource(precision)
                        val link = state.getJSONObject("link")
                        require(!link.has("placement"))
                        decodePrecisionDerivative(link.getJSONObject("derivative"), originalProfile(link),
                            independentProfile = version != LAYERED_PRECISION_LINK_VERSION)
                    }
                    ASSIGNED_PNG_PRECISION_VERSION -> {
                        require(precision != null && precision.length() == 5 &&
                            !precision.has(PRECISION_FORMAT) && !state.has("link"))
                        precision.assignedSourceProfile()
                    }
                    DNG_PRECISION_VERSION -> require(precision != null &&
                        precision.opt(PRECISION_FORMAT) == RegularPrecisionFormat.DNG.name && !state.has("link"))
                    TIFF_PRECISION_VERSION -> require(precision != null &&
                        precision.opt(PRECISION_FORMAT) == RegularPrecisionFormat.TIFF16.name && !state.has("link"))
                    ASSIGNED_TIFF_PRECISION_VERSION -> {
                        require(precision != null && precision.length() == 6 &&
                            precision.opt(PRECISION_FORMAT) == RegularPrecisionFormat.TIFF16.name && !state.has("link"))
                        precision.assignedSourceProfile()
                    }
                    HDR_FLOAT_VERSION -> require(precision != null &&
                        precision.opt(PRECISION_FORMAT) == RegularPrecisionFormat.HDR_FLOAT.name &&
                        state.getString("mode") == NativeWorkMode.REGULAR.name &&
                        !state.has("pro") && !state.has("link"))
                    FOCUS_FLOAT_VERSION -> require(precision != null &&
                        precision.opt(PRECISION_FORMAT) == RegularPrecisionFormat.FOCUS_FLOAT.name &&
                        state.getString("mode") == NativeWorkMode.REGULAR.name &&
                        !state.has("pro") && !state.has("link"))
                    PANORAMA_FLOAT_VERSION -> require(precision != null &&
                        precision.opt(PRECISION_FORMAT) == RegularPrecisionFormat.PANORAMA_FLOAT.name &&
                        state.getString("mode") == NativeWorkMode.REGULAR.name &&
                        !state.has("pro") && !state.has("link"))
                    NIKON_D1H_NEF_VERSION -> require(precision != null &&
                        precision.opt(PRECISION_FORMAT) == RegularPrecisionFormat.NIKON_D1H_NEF.name &&
                        !state.has("link"))
                    NIKON_D2H_NEF_VERSION -> require(precision != null &&
                        precision.opt(PRECISION_FORMAT) == RegularPrecisionFormat.NIKON_D2H_NEF.name &&
                        !state.has("link"))
                    CANON_350D_CR2_VERSION -> require(precision != null &&
                        precision.opt(PRECISION_FORMAT) == RegularPrecisionFormat.CANON_350D_CR2.name &&
                        !state.has("link"))
                    CANON_450D_CR2_VERSION -> require(precision != null &&
                        precision.opt(PRECISION_FORMAT) == RegularPrecisionFormat.CANON_450D_CR2.name &&
                        !state.has("link"))
                    CANON_400D_CR2_VERSION -> require(precision != null &&
                        precision.opt(PRECISION_FORMAT) == RegularPrecisionFormat.CANON_400D_CR2.name &&
                        !state.has("link"))
                    CANON_40D_CR2_VERSION -> require(precision != null &&
                        precision.opt(PRECISION_FORMAT) == RegularPrecisionFormat.CANON_40D_CR2.name &&
                        !state.has("link"))
                    REC2020_PQ_PNG16_VERSION -> require(precision != null &&
                        precision.opt(PRECISION_FORMAT) == RegularPrecisionFormat.REC2020_PQ_PNG16.name &&
                        state.getString("mode") == NativeWorkMode.REGULAR.name &&
                        !state.has("pro") && !state.has("link"))
                    CANON_30D_CR2_VERSION -> require(precision != null &&
                        precision.opt(PRECISION_FORMAT) == RegularPrecisionFormat.CANON_30D_CR2.name &&
                        !state.has("link"))
                    CANON_1000D_CR2_VERSION -> require(precision != null &&
                        precision.opt(PRECISION_FORMAT) == RegularPrecisionFormat.CANON_1000D_CR2.name &&
                        !state.has("link"))
                    CANON_20D_CR2_VERSION -> require(precision != null &&
                        precision.opt(PRECISION_FORMAT) == RegularPrecisionFormat.CANON_20D_CR2.name &&
                        !state.has("link"))
                    CANON_500D_CR2_VERSION -> require(precision != null &&
                        precision.opt(PRECISION_FORMAT) == RegularPrecisionFormat.CANON_500D_CR2.name &&
                        !state.has("link"))
                    SONY_A7S_III_ARW_VERSION -> require(precision != null &&
                        precision.opt(PRECISION_FORMAT) == RegularPrecisionFormat.SONY_A7S_III_ARW.name &&
                        !state.has("link"))
                    else -> throw IllegalArgumentException("Unsupported native work version")
                }
            }
    }

    fun decode(ref: NativeManifestRef): NativeWorkState = decode(open(ref))

    private fun decode(json: JSONObject): NativeWorkState {
        val version = admissionVersion(json)
        val tiff = version == TIFF_LINK_VERSION
        val profiled = separatesSourceProfile(version)
        val format = when (version) {
            TIFF_LINK_VERSION -> if (json.optJSONObject("regular")?.optJSONObject(PRECISION_SOURCE)
                    ?.opt(PRECISION_FORMAT) == RegularPrecisionFormat.TIFF16.name) RegularPrecisionFormat.TIFF16
                else RegularPrecisionFormat.PNG16
            DNG_PRECISION_VERSION -> RegularPrecisionFormat.DNG
            TIFF_PRECISION_VERSION, ASSIGNED_TIFF_PRECISION_VERSION -> RegularPrecisionFormat.TIFF16
            HDR_FLOAT_VERSION -> RegularPrecisionFormat.HDR_FLOAT
            FOCUS_FLOAT_VERSION -> RegularPrecisionFormat.FOCUS_FLOAT
            PANORAMA_FLOAT_VERSION -> RegularPrecisionFormat.PANORAMA_FLOAT
            NIKON_D1H_NEF_VERSION -> RegularPrecisionFormat.NIKON_D1H_NEF
            NIKON_D2H_NEF_VERSION -> RegularPrecisionFormat.NIKON_D2H_NEF
            CANON_350D_CR2_VERSION -> RegularPrecisionFormat.CANON_350D_CR2
            CANON_450D_CR2_VERSION -> RegularPrecisionFormat.CANON_450D_CR2
            CANON_400D_CR2_VERSION -> RegularPrecisionFormat.CANON_400D_CR2
            CANON_40D_CR2_VERSION -> RegularPrecisionFormat.CANON_40D_CR2
            REC2020_PQ_PNG16_VERSION -> RegularPrecisionFormat.REC2020_PQ_PNG16
            CANON_30D_CR2_VERSION -> RegularPrecisionFormat.CANON_30D_CR2
            CANON_1000D_CR2_VERSION -> RegularPrecisionFormat.CANON_1000D_CR2
            CANON_20D_CR2_VERSION -> RegularPrecisionFormat.CANON_20D_CR2
            SONY_A7S_III_ARW_VERSION -> RegularPrecisionFormat.SONY_A7S_III_ARW
            CANON_500D_CR2_VERSION -> RegularPrecisionFormat.CANON_500D_CR2
            else -> RegularPrecisionFormat.PNG16
        }
        val link = json.optJSONObject("link")
        val precisionProfile = if (profiled) link?.let(::originalProfile) else linkedPngProfile(version)
        val state = NativeWorkState(
            checkedKey(json.getString("id")), NativeWorkMode.valueOf(json.getString("mode")),
            json.optJSONObject("regular")?.let { decodeRegularState(it, format) },
            json.optJSONObject("pro")?.let(::decodeProState),
            link?.let { decodeLink(it, precisionProfile, profiled) }
        )
        require(state.activeExists())
        if (tiff) require(usesTiffSource(state))
        if (isLayeredLinkVersion(version)) {
            val topology = layeredTopologyVersion(state)
            val usesTopology = version == LAYERED_ISOLATED_GROUP_LINK_VERSION || version == LAYERED_GROUP_MASK_LINK_VERSION ||
                version == LAYERED_NESTED_GROUP_LINK_VERSION || version == LAYERED_CLIP_LINK_VERSION ||
                version == LAYERED_GROUP_CLIP_LINK_VERSION
            require(if (usesTopology) version == topology else topology == null)
            if (!usesTopology) {
                val apertureVersion = layeredApertureVersion(state)
                val hasAperture = version == LAYERED_MASK_LINK_VERSION || version == LAYERED_FEATHER_LINK_VERSION ||
                    version == LAYERED_OWNED_MASK_LINK_VERSION
                require(if (hasAperture) version == apertureVersion else apertureVersion == null)
                if (!hasAperture) require(usesLayeredDetail(state) == (version == LAYERED_DETAIL_LINK_VERSION))
            }
            when (version) {
                LAYERED_DETAIL_LINK_VERSION, LAYERED_MASK_LINK_VERSION, LAYERED_FEATHER_LINK_VERSION,
                LAYERED_OWNED_MASK_LINK_VERSION, LAYERED_ISOLATED_GROUP_LINK_VERSION,
                LAYERED_GROUP_MASK_LINK_VERSION, LAYERED_NESTED_GROUP_LINK_VERSION, LAYERED_CLIP_LINK_VERSION,
                LAYERED_GROUP_CLIP_LINK_VERSION -> Unit
                LAYERED_EXTENDED_LINK_VERSION -> require(usesLargerLayeredGraph(state))
                else -> {
                    // A two-photo link could retain a wider, independent Undo document.
                    val parent = pro(requireNotNull(state.link?.derivative).parent)
                    require(parent.layers.size == 2)
                    require(usesLinkedProfileEdit(state) == (version == LAYERED_CONVERTED_LINK_VERSION))
                }
            }
            verifyLayeredPrecisionLink(state, requireNotNull(precisionProfile))
        } else if (precisionProfile != null) {
            verifyPrecisionLink(state, precisionProfile, if (profiled) null else managedPngLink(version), originalFormat(tiff))
        }
        require(usesLayeredAssignment(state) == (json.get("version") == LAYERED_ASSIGNED_LINK_VERSION)) {
            "The retained layered profile assignment does not match the native work version."
        }
        return state
    }

    private fun linkedPrecisionLayers(state: NativeWorkState): Sequence<ProLayer> {
        val placement = state.link?.ownedPlacementId ?: return emptySequence()
        val pro = state.pro ?: return emptySequence()
        return sequenceOf(pro.document, pro.reset, pro.entry).filterNotNull().flatMap { it.layers.asSequence() }
            .filter { it.nativePlacementId == placement && it.precisionPng16 != null }
    }

    private fun linkedPrecisionOriginals(state: NativeWorkState): Sequence<ProPrecisionPngRef> =
        linkedPrecisionLayers(state).mapNotNull { it.precisionPng16 }

    private fun usesLargerLayeredGraph(state: NativeWorkState): Boolean {
        val parent = state.link?.derivative?.parent?.let(::pro)
        if (parent != null && parent.layers.size > 2) return true
        return retainedProDocuments(state.pro).any { it.layers.size > 2 && ProPrecisionBridge.isLayeredPrecision(it) }
    }

    private fun layeredTopologyVersion(state: NativeWorkState): Int? {
        val parent = state.link?.derivative?.parent?.let(::pro) ?: return null
        return when {
            ProPrecisionBridge.hasLayeredGroupClipping(parent) -> LAYERED_GROUP_CLIP_LINK_VERSION
            ProPrecisionBridge.hasLayeredClipping(parent) -> LAYERED_CLIP_LINK_VERSION
            ProPrecisionBridge.hasNestedLayeredGroups(parent) -> LAYERED_NESTED_GROUP_LINK_VERSION
            ProPrecisionBridge.hasLayeredGroupMasks(parent) -> LAYERED_GROUP_MASK_LINK_VERSION
            ProPrecisionBridge.hasLayeredGroups(parent) -> LAYERED_ISOLATED_GROUP_LINK_VERSION
            else -> null
        }
    }

    private fun layeredApertureVersion(state: NativeWorkState): Int? {
        val layers = state.link?.derivative?.parent?.let(::pro)?.layers ?: return null
        return when {
            layers.any { it.compoundMask != null || it.paintedMask != null } -> LAYERED_OWNED_MASK_LINK_VERSION
            layers.any { (it.mask?.feather ?: 0f) > 0f } -> LAYERED_FEATHER_LINK_VERSION
            layers.any { it.mask != null } -> LAYERED_MASK_LINK_VERSION
            else -> null
        }
    }

    private fun usesLayeredDetail(state: NativeWorkState): Boolean {
        val parent = state.link?.derivative?.parent?.let(::pro)
        if (parent?.linkedFinishes?.any { !finishRecipe(it).precisionDetail.isNeutral } == true) return true
        return retainedProDocuments(state.pro).filter(ProPrecisionBridge::isLayeredPrecision)
            .flatMap { it.linkedFinishes.asSequence() }
            .distinctBy { it.sha to it.proParentSha }.any { finish ->
                if (finishRecipe(finish).precisionDetail.isNeutral) return@any false
                // A stored single-photo Detail finish can still occur in independent history.
                val record = files.record(finish.proParentSha)
                if (!NativeWorkFiles.regular(record)) throw NativeWorkUnavailable()
                val finishParent = pro(NativeRevisionRef(NativeWorkMode.PRO, finish.proParentSha, record.length()))
                ProPrecisionBridge.isLayeredPrecision(finishParent)
            }
    }

    private fun usesLinkedProfileEdit(state: NativeWorkState): Boolean {
        val link = state.link
        val derived = link?.derivative?.precisionPng16
        if (derived != null && derived.profile != link?.precisionProfile) return true
        return retainedProDocuments(state.pro).flatMap { it.linkedFinishes.asSequence() }
            .distinctBy { it.sha }.any { !finishRecipe(it).precisionProfile.isNeutral }
    }

    private fun retainedProDocuments(work: NativeProState?): Sequence<ProDocument> {
        work ?: return emptySequence()
        val entries = work.history.undo.asSequence() + work.history.redo.asSequence()
        val baselines = work.baselines.values.asSequence().flatMap { sequenceOf(it.entryDocument, it.savedDocument) }
        return (sequenceOf(work.document, work.reset, work.entry) +
            entries.flatMap { sequenceOf(it.document, it.resetDocument) } + baselines).filterNotNull()
    }

    private fun usesLayeredAssignment(state: NativeWorkState): Boolean =
        usesLayeredAssignment(retainedProDocuments(state.pro) +
            sequenceOf(state.link?.derivative?.parent, state.link?.proOrigin).filterNotNull().map(::pro))

    private fun usesLayeredAssignment(documents: Sequence<ProDocument>): Boolean =
        documents.filter(ProPrecisionBridge::isLayeredPrecision)
            .flatMap { it.linkedFinishes.asSequence() }
            .distinctBy { it.sha }.any { finishRecipe(it).precisionProfile.assignedSource != null }

    // Legacy named loaders read only the requested workspace, but must inspect every retained
    // Pro context before accepting an old label. Do not add unrelated Regular admission checks.
    private fun usesLayeredAssignment(root: JSONObject): Boolean {
        fun refs(value: JSONObject, vararg keys: String): Sequence<NativeRevisionRef> =
            keys.asSequence().mapNotNull { value.optJSONObject(it) }.map { readRef(it, NativeWorkMode.PRO) }
        val references = sequence {
            root.optJSONObject("pro")?.let { work ->
                yieldAll(refs(work, "document", "reset", "entry"))
                if (work.has("history")) {
                    val history = work.getJSONObject("history")
                    val undo = history.getJSONArray("undo")
                    val redo = history.getJSONArray("redo")
                    if (undo.length() + redo.length() > NativeWorkFiles.MAX_HISTORY) throw NativeWorkLimit()
                    for (entries in listOf(undo, redo)) {
                        for (index in 0 until entries.length()) {
                            yieldAll(refs(entries.getJSONObject(index), "document", "reset"))
                        }
                    }
                }
                if (work.has("baselines")) {
                    val baselines = work.getJSONArray("baselines")
                    require(baselines.length() <= 2 * NativeWorkFiles.MAX_HISTORY + 1)
                    for (index in 0 until baselines.length()) {
                        yieldAll(refs(baselines.getJSONObject(index), "entry", "saved"))
                    }
                }
            }
            root.optJSONObject("link")?.let { link ->
                link.optJSONObject("derivative")?.let { yieldAll(refs(it, "parent")) }
                yieldAll(refs(link, "pro"))
            }
        }
        return usesLayeredAssignment(references.map(::pro))
    }

    private fun usesTiffSource(state: NativeWorkState): Boolean =
        retainedProDocuments(state.pro).any { doc -> doc.layers.any { it.precisionPng16?.isTiffSource == true } }

    private fun originalFormat(tiff: Boolean): RegularPrecisionFormat =
        if (tiff) RegularPrecisionFormat.TIFF16 else RegularPrecisionFormat.PNG16

    // Legacy versions state whether the original is managed in the version itself.
    private fun verifyPrecisionLink(
        state: NativeWorkState, profile: RegularWorkingProfile, legacyManaged: Boolean?, sourceFormat: RegularPrecisionFormat
    ) {
        val regular = requireNotNull(state.regular)
        val source = requireNotNull(regular.precision)
        requireNotNull(state.pro)
        val link = requireNotNull(state.link)
        val derivative = link.derivative
        val regularFormat = if (derivative == null) sourceFormat else RegularPrecisionFormat.PNG16
        require(regular.precisionFormat == regularFormat &&
            link.ownedPlacementId != null && link.precisionProfile == profile)
        val originals = linkedPrecisionOriginals(state).toList()
        val managed = legacyManaged ?: requireNotNull(originals.firstOrNull()).hasManagedProfile
        require(!managed || originals.isNotEmpty())
        require(originals.all { it.profile == profile && it.hasManagedProfile == managed && it.sourceFormat == sourceFormat })
        if (derivative == null) {
            if (sourceFormat == RegularPrecisionFormat.TIFF16) {
                require(linkedPrecisionLayers(state).all { it.uri == regular.uri.toString() })
            }
            require(managed || source.assignedSourceProfile == null)
            require(originals.all {
                ProPrecisionBridge.typedIdentity(it) == source &&
                    (!managed || it.profileEdits == regular.document.precisionProfile)
            })
        } else {
            val derivativeProfile = if (legacyManaged != null) profile else {
                val parent = pro(derivative.parent)
                val original = parent.layers.singleOrNull()?.takeIf { it.nativePlacementId == link.ownedPlacementId }
                    ?.precisionPng16
                require(original != null && original == originals.first())
                ProPrecisionBridge.outputProfile(profile, parent.linkedFinishes.map(::finishRecipe))
            }
            require(source.assignedSourceProfile == null && regular.uri == derivative.uri &&
                derivative.precisionPng16 == ProPrecisionBridge.photoRef(source, derivativeProfile))
        }
    }

    private fun verifyLayeredPrecisionLink(state: NativeWorkState, profile: RegularWorkingProfile) {
        val regular = requireNotNull(state.regular)
        val source = requireNotNull(regular.precision)
        val link = requireNotNull(state.link)
        val derivative = requireNotNull(link.derivative)
        val work = requireNotNull(state.pro)
        require(link.isLayeredPrecision && link.precisionProfile == profile)
        val parent = pro(derivative.parent)
        val finishes = parent.linkedFinishes.map(::finishRecipe)
        require(finishes.all(ProPrecisionBridge::supportsLayeredFinish))
        val outputProfile = ProPrecisionBridge.outputProfile(profile, finishes)
        require(regular.precisionFormat == RegularPrecisionFormat.PNG16 && source.assignedSourceProfile == null &&
            regular.uri == derivative.uri && derivative.precisionPng16 == ProPrecisionBridge.photoRef(source, outputProfile))
        val size = ProPrecisionBridge.layeredBridgeSize(parent, profile)
        require(derivative.size == size && link.regularInput == size)
        val parents = parent.layers
        val ids = parents.mapTo(mutableSetOf()) { it.layerId }
        require(retainedProDocuments(work).any { retained ->
            val pair = retained.layers.filter { it.layerId in ids }
            pair.size == parents.size && pair.zip(parents).all { (layer, original) ->
                layer.layerId == original.layerId && layer.nativePlacementId == original.nativePlacementId &&
                    layer.uri == original.uri && layer.precisionPng16 == original.precisionPng16
            }
        }) { "The layered precision sources do not match a retained Pro layer pair." }
        verifyLayeredDerivativeBinding(derivative.parent, derivative.sha)
    }

    private fun NativeWorkState.activeExists(): Boolean =
        if (mode == NativeWorkMode.REGULAR) regular != null else pro != null

    private fun encodeRegularState(state: NativeRegularState): JSONObject = JSONObject()
        .put("owner", checkedKey(state.ownerId))
        .put("source", checkedKey(state.sourceId))
        .put("sourceRevision", validRevision(state.sourceRevision))
        .put("contentRevision", validRevision(state.contentRevision))
        .put("uri", keepSource(state.uri))
        .put("document", jsonRef(regular(state.document)))
        .put("entry", jsonRef(regular(state.entry)))
        .put("clean", jsonRef(regular(state.clean)))
        .put("reset", jsonRef(regular(state.reset)))
        .put("history", history(state.history.undo, state.history.redo, REGULAR_HISTORY) { jsonRef(regular(it)) })
        .apply {
            state.savedRef?.let { put("saved", namedRef(it, ProjectKind.PHOTO)) }
            state.viewport?.let { view ->
                put("viewport", JSONObject()
                    .put("tool", view.tool)
                    .put("zoom", view.zoom.toRawBits())
                    .put("panX", view.panX.toRawBits())
                    .put("panY", view.panY.toRawBits())
                    .apply {
                        view.selectedStickerId?.let { put("selectedSticker", it.toString()) }
                        view.selectedObjectIndex?.let { put("selectedObject", it) }
                        view.cropAdjustment?.let { put("cropAdjustment", it.name) }
                        view.precisionControl?.let { put("precisionControl", it.name) }
                        view.frameControl?.let { put("frameControl", it.name) }
                        view.developTarget?.let { target ->
                            val record = JSONObject()
                            when (target) {
                                is NativeRegularDevelopTarget.Slider -> record.put("kind", "slider").put("name", target.name)
                                is NativeRegularDevelopTarget.Mixer -> record.put("kind", "mix")
                                    .put("band", target.band.name).put("axis", target.axis)
                                is NativeRegularDevelopTarget.Curve -> record.put("kind", "curve")
                                    .put("channel", target.channel.name).put("knot", target.knot)
                            }
                            put("developTarget", record)
                        }
                        view.draw?.let { draw ->
                            put("draw", JSONObject()
                                .put("color", draw.color)
                                .put("thickness", draw.thickness.toRawBits())
                                .put("opacity", draw.opacity.toRawBits())
                                .put("eraser", draw.eraser)
                                .apply { draw.strokeMode?.let { put("strokeMode", it.name) } })
                        }
                    })
            }
            state.ordinaryOriginalProof?.let { proof ->
                put(ORDINARY_ORIGINAL_PROOF, sizeJson(proof.size)
                    .put("sha256", proof.sha256).put("bytes", proof.bytes))
            }
            state.precision?.let { precision ->
                val source = JSONObject().put("sha256", checkedSha(precision.sha256))
                    .put("bytes", precision.byteLength).put("width", precision.width).put("height", precision.height)
                if (state.precisionFormat != RegularPrecisionFormat.PNG16) {
                    source.put(PRECISION_FORMAT, state.precisionFormat.name)
                }
                precision.assignedSourceProfile?.let { source.put(ASSIGNED_SOURCE_PROFILE, it.token) }
                put(PRECISION_SOURCE, source)
            }
        }

    private fun decodeOrdinaryOriginalProof(json: JSONObject): ProMaskSourceRef {
        require(json.keys().asSequence().toSet() == setOf("width", "height", "sha256", "bytes"))
        val sha = json.get("sha256") as? String ?: throw IllegalArgumentException("Invalid ordinary original digest.")
        val bytes = when (val count = json.get("bytes")) {
            is Int -> count.toLong()
            is Long -> count
            else -> throw IllegalArgumentException("Invalid ordinary original byte count.")
        }
        val width = json.get("width")
        val height = json.get("height")
        require(width is Int && height is Int)
        return ProMaskSourceRef(sha, bytes, ProPixelSize(width, height))
    }

    private fun decodeRegularState(json: JSONObject, format: RegularPrecisionFormat): NativeRegularState {
        val precision = json.optJSONObject(PRECISION_SOURCE)?.let(::decodeRegularPrecisionSource)
        val history = readHistory(json.getJSONObject("history"), REGULAR_HISTORY) {
            regular(readRef(it, NativeWorkMode.REGULAR))
        }
        return NativeRegularState(
            checkedKey(json.getString("owner")), checkedKey(json.getString("source")),
            validRevision(json.getLong("sourceRevision")), validRevision(json.getLong("contentRevision")),
            sourceUri(json.getString("uri")), regular(readRef(json.getJSONObject("document"), NativeWorkMode.REGULAR)),
            regular(readRef(json.getJSONObject("entry"), NativeWorkMode.REGULAR)),
            regular(readRef(json.getJSONObject("clean"), NativeWorkMode.REGULAR)),
            regular(readRef(json.getJSONObject("reset"), NativeWorkMode.REGULAR)),
            EditHistory(history.first, history.second),
            json.optJSONObject("saved")?.let { namedRef(it, ProjectKind.PHOTO) },
            precision = precision,
            precisionFormat = format,
            ordinaryOriginalProof = if (json.has(ORDINARY_ORIGINAL_PROOF)) {
                decodeOrdinaryOriginalProof(json.getJSONObject(ORDINARY_ORIGINAL_PROOF))
            } else null,
            viewport = json.opt("viewport")?.let { value ->
                val view = value as? JSONObject ?: throw IllegalArgumentException("Invalid Regular viewport.")
                val tool = view.opt("tool") as? String ?: throw IllegalArgumentException("Invalid Regular viewport tool.")
                fun component(key: String, source: JSONObject = view): Float {
                    val bits = source.opt(key) as? Int ?: throw IllegalArgumentException("Invalid Regular viewport $key.")
                    return Float.fromBits(bits)
                }
                val stickerId = view.opt("selectedSticker")?.let { value ->
                    val id = value as? String ?: throw IllegalArgumentException("Invalid selected Regular sticker.")
                    UUID.fromString(id).also { require(it.toString() == id) }
                }
                val objectIndex = view.opt("selectedObject")?.let { value ->
                    value as? Int ?: throw IllegalArgumentException("Invalid selected Regular object.")
                }
                val draw = view.opt("draw")?.let { value ->
                    val settings = value as? JSONObject ?: throw IllegalArgumentException("Invalid Regular Draw settings.")
                    val color = settings.opt("color") as? Int ?: throw IllegalArgumentException("Invalid Regular ink color.")
                    val eraser = settings.opt("eraser") as? Boolean ?: throw IllegalArgumentException("Invalid Regular eraser state.")
                    val strokeMode = settings.opt("strokeMode")?.let { value ->
                        val name = value as? String ?: throw IllegalArgumentException("Invalid Regular stroke mode.")
                        NativeRegularStrokeMode.valueOf(name)
                    }
                    NativeRegularDrawState(color, component("thickness", settings), component("opacity", settings),
                        eraser, strokeMode)
                }
                val developTarget = view.opt("developTarget")?.let { value ->
                    val target = value as? JSONObject ?: throw IllegalArgumentException("Invalid Regular Develop target.")
                    fun name(key: String): String = target.opt(key) as? String
                        ?: throw IllegalArgumentException("Invalid Regular Develop $key.")
                    fun index(key: String): Int = target.opt(key) as? Int
                        ?: throw IllegalArgumentException("Invalid Regular Develop $key.")
                    when (name("kind")) {
                        "slider" -> NativeRegularDevelopTarget.Slider(name("name"))
                        "mix" -> NativeRegularDevelopTarget.Mixer(ColorBand.valueOf(name("band")), index("axis"))
                        "curve" -> NativeRegularDevelopTarget.Curve(CurveChannel.valueOf(name("channel")), index("knot"))
                        else -> throw IllegalArgumentException("Invalid Regular Develop target kind.")
                    }
                }
                val cropAdjustment = view.opt("cropAdjustment")?.let { value ->
                    val name = value as? String ?: throw IllegalArgumentException("Invalid Regular Crop target.")
                    CropAdjustment.valueOf(name)
                }
                val precisionControl = view.opt("precisionControl")?.let { value ->
                    val name = value as? String ?: throw IllegalArgumentException("Invalid precision Develop control.")
                    DevelopControl.valueOf(name)
                }
                val frameControl = view.opt("frameControl")?.let { value ->
                    val name = value as? String ?: throw IllegalArgumentException("Invalid Regular Frame control.")
                    RegularFrameControl.valueOf(name)
                }
                NativeRegularViewport(tool, component("zoom"), component("panX"), component("panY"), stickerId,
                    objectIndex, draw, developTarget, cropAdjustment, precisionControl, frameControl)
            }
        ).also {
            validateWorkingProfileUse(it)
            if (it.precision != null) validatePrecisionRegular(it)
        }
    }

    private fun decodeRegularPrecisionSource(source: JSONObject): RegularPrecisionSource.Identity {
        val sha = source.opt("sha256") as? String
            ?: throw IllegalArgumentException("Invalid precision source digest.")
        return RegularPrecisionSource.Identity(
            checkedSha(sha), source.precisionInteger("bytes"),
            Math.toIntExact(source.precisionInteger("width")), Math.toIntExact(source.precisionInteger("height")),
            if (source.has(ASSIGNED_SOURCE_PROFILE)) source.assignedSourceProfile() else null
        )
    }

    private fun JSONObject.assignedSourceProfile(): RegularWorkingProfile {
        val token = opt(ASSIGNED_SOURCE_PROFILE) as? String
            ?: throw IllegalArgumentException("Invalid precision source assignment.")
        return RegularWorkingProfile.fromToken(token)
            ?: throw IllegalArgumentException("Unsupported precision source assignment.")
    }

    private fun JSONObject.precisionInteger(key: String): Long {
        val number = opt(key) as? Number ?: throw IllegalArgumentException("Invalid precision source " + key + ".")
        return number.toLong().also { require(it.toDouble() == number.toDouble()) }
    }

    private fun NativeRegularState.documents(): Sequence<EditDocument> =
        sequenceOf(document, entry, clean, reset) + history.undo.asSequence() + history.redo.asSequence()

    private fun validateWorkingProfileUse(state: NativeRegularState) {
        if (state.precision == null || !state.precisionFormat.supportsWorkingProfile()) {
            require(state.documents().all { it.precisionProfile.isNeutral }) {
                "This source cannot reopen working-profile edits."
            }
        }
    }

    private fun validatePrecisionRegular(state: NativeRegularState) {
        val identity = requireNotNull(state.precision)
        if (identity.assignedSourceProfile != null) {
            require(identity.matchesFormat(state.precisionFormat)) {
                "A precision source assignment requires a supported PNG16 or TIFF16 original."
            }
        }
        if (state.precisionFormat == RegularPrecisionFormat.HDR_FLOAT) {
            val identity = requireNotNull(state.precision)
            require(files.ownsRegularManagedSource(state.uri, identity, RegularPrecisionFormat.HDR_FLOAT) &&
                identity.width in RegularHdrAlignment.MIN_EDGE / 2..RegularHdrSource.MAX_EDGE &&
                identity.height in RegularHdrAlignment.MIN_EDGE / 2..RegularHdrSource.MAX_EDGE &&
                identity.width.toLong() * identity.height <= RegularHdrSource.MAX_PIXELS) {
                "The native HDR source identity is invalid."
            }
        }
        if (state.precisionFormat == RegularPrecisionFormat.FOCUS_FLOAT) {
            val identity = requireNotNull(state.precision)
            require(files.ownsRegularManagedSource(state.uri, identity, RegularPrecisionFormat.FOCUS_FLOAT) &&
                identity.width in RegularHdrAlignment.MIN_EDGE / 2..RegularFocusSource.MAX_EDGE &&
                identity.height in RegularHdrAlignment.MIN_EDGE / 2..RegularFocusSource.MAX_EDGE &&
                identity.width.toLong() * identity.height <= RegularFocusSource.MAX_PIXELS) {
                "The native focus source identity is invalid."
            }
        }
        if (state.precisionFormat == RegularPrecisionFormat.PANORAMA_FLOAT) {
            val identity = requireNotNull(state.precision)
            require(files.ownsRegularManagedSource(state.uri, identity, RegularPrecisionFormat.PANORAMA_FLOAT) &&
                identity.width in RegularPanoramaDevelop.MIN_EDGE..RegularPanoramaSource.MAX_EDGE &&
                identity.height in RegularPanoramaDevelop.MIN_EDGE..RegularPanoramaSource.MAX_EDGE &&
                identity.width.toLong() * identity.height <= RegularPanoramaSource.MAX_PIXELS) {
                "The native panorama identity is invalid."
            }
        }
        if (state.precisionFormat == RegularPrecisionFormat.REC2020_PQ_PNG16) {
            require(requireNotNull(state.precision).matchesFormat(state.precisionFormat)) {
                "The native HDR PQ source identity is invalid."
            }
        }
        RegularRawCameraCapability.forFormat(state.precisionFormat)?.let { camera ->
            require(camera.acceptsIdentity(requireNotNull(state.precision))) { "Invalid ${camera.camera} sensor identity." }
        }
        if (state.precisionFormat == RegularPrecisionFormat.DNG) {
            val identity = requireNotNull(state.precision)
            require(identity.width >= 2 && identity.height >= 2) { "Invalid DNG active dimensions." }
        }
        require(state.documents().all(EditDocument::supportsPrecisionRecipe)) {
            "This precision source can only reopen supported development edits."
        }
    }

    fun linkedRegular(name: String, ref: NativeManifestRef): SavedProject? {
        val root = open(ref)
        if (root.getString("mode") != NativeWorkMode.REGULAR.name) return null
        if (separatesSourceProfile(admissionVersion(root))) {
            val current = requireNotNull(decode(root).regular)
            return SavedProject(name, current.uri, current.document, ref)
        }
        require(!usesLayeredAssignment(root))
        val state = root.getJSONObject("regular")
        return SavedProject(name, sourceUri(state.getString("uri")),
            regular(readRef(state.getJSONObject("document"), NativeWorkMode.REGULAR)), ref)
    }

    fun linkedPro(ref: NativeManifestRef): ProStore.SavedProject? {
        val root = open(ref)
        if (root.getString("mode") != NativeWorkMode.PRO.name) return null
        if (separatesSourceProfile(admissionVersion(root))) {
            val current = requireNotNull(decode(root).pro)
            if (!ProMath.valid(current.document)) return null
            return ProStore.SavedProject(current.document, current.reset ?: current.document, ref)
        }
        require(!usesLayeredAssignment(root))
        val state = root.getJSONObject("pro")
        val doc = pro(readRef(state.getJSONObject("document"), NativeWorkMode.PRO))
        val reset = state.optJSONObject("reset")?.let { pro(readRef(it, NativeWorkMode.PRO)) } ?: doc
        if (!ProMath.valid(doc)) return null
        return ProStore.SavedProject(doc, reset, ref)
    }

    private fun encodeProState(state: NativeProState): JSONObject = JSONObject()
        .put("owner", checkedKey(state.ownerId)).put("document", jsonRef(pro(state.document)))
        .put("established", state.documentEstablished)
        .put("sourceRevision", validRevision(state.sourceRevision))
        .put("contentRevision", validRevision(state.contentRevision))
        .put("selected", state.selectedLayer)
        .put("target", encodeTarget(state.saveTarget))
        .put("nextWorkId", validRevision(state.nextWorkId))
        .put("history", history(state.history.undo, state.history.redo, NativeWorkFiles.MAX_HISTORY, ::encodeProHistory))
        .apply {
            state.entry?.let { put("entry", jsonRef(pro(it))) }
            state.reset?.let { put("reset", jsonRef(pro(it))) }
            require(state.baselines.size <= 2 * NativeWorkFiles.MAX_HISTORY + 1)
            put("baselines", JSONArray().also { baselines ->
                state.baselines.toSortedMap().forEach { (id, baseline) ->
                    baselines.put(JSONObject().put("workId", validRevision(id))
                        .put("entry", jsonRef(pro(baseline.entryDocument))).apply {
                            baseline.savedDocument?.let { put("saved", jsonRef(pro(it))) }
                        })
                }
            })
            state.settledContext?.let { put("settledContext", encodeProView(it)) }
        }

    private fun decodeProState(json: JSONObject): NativeProState {
        val document = pro(readRef(json.getJSONObject("document"), NativeWorkMode.PRO))
        val history = readHistory(json.getJSONObject("history"), NativeWorkFiles.MAX_HISTORY, ::decodeProHistory)
        val baselines = json.getJSONArray("baselines")
        require(baselines.length() <= 2 * NativeWorkFiles.MAX_HISTORY + 1)
        val state = NativeProState(
            checkedKey(json.getString("owner")), document, json.getBoolean("established"),
            validRevision(json.getLong("contentRevision")), validRevision(json.getLong("sourceRevision")),
            selected(json.getInt("selected"), document), decodeTarget(json.getJSONObject("target")),
            validRevision(json.getLong("nextWorkId")),
            json.optJSONObject("entry")?.let { pro(readRef(it, NativeWorkMode.PRO)) },
            json.optJSONObject("reset")?.let { pro(readRef(it, NativeWorkMode.PRO)) },
            (0 until baselines.length()).associate {
                val value = baselines.getJSONObject(it)
                validRevision(value.getLong("workId")) to ProWorkBaseline(
                    pro(readRef(value.getJSONObject("entry"), NativeWorkMode.PRO)),
                    value.optJSONObject("saved")?.let { ref -> pro(readRef(ref, NativeWorkMode.PRO)) }
                )
            },
            ProHistory(history.first, history.second)
        )
        if (!json.has("settledContext")) return state
        val view = try {
            readProView(requireNotNull(json.optJSONObject("settledContext")))
        } catch (_: IllegalArgumentException) {
            // A bad optional view must not make an otherwise healthy document inaccessible.
            NativeProViewContext.neutral(state.saveTarget.workId, state.contentRevision, state.sourceRevision).copy(selectionUnavailable = true)
        }
        return state.copy(settledContext = normalizeProView(state, view))
    }

    private fun normalizeProView(state: NativeProState, view: NativeProViewContext): NativeProViewContext =
        view.normalizedFor(state.document, state.saveTarget.workId, state.contentRevision, state.sourceRevision)

    private fun encodeProView(view: NativeProViewContext): JSONObject {
        val target = when (val selection = view.target) {
            is NativeProViewTarget.Group -> JSONObject().put("kind", "group").put("id", selection.id)
            is NativeProViewTarget.Leaf -> JSONObject().put("kind", "leaf").put("id", selection.id)
            NativeProViewTarget.None -> JSONObject().put("kind", "none")
        }
        return JSONObject().put("workId", view.workId)
            .put("contentRevision", view.contentRevision).put("sourceRevision", view.sourceRevision)
            .put("target", target).put("tool", view.tool.name).apply {
                view.viewport?.let { viewport ->
                    val basis = JSONObject().put("aspect", viewport.basis.aspect.name)
                        .put("background", viewport.basis.background.name).apply {
                            viewport.basis.sourceAspectRatio?.let { put("sourceAspect", it.toRawBits()) }
                            viewport.basis.canvasSize?.let { put("size", sizeJson(it)) }
                        }
                    put("viewport", JSONObject().put("zoom", viewport.zoom.toRawBits())
                        .put("x", viewport.x.toRawBits()).put("y", viewport.y.toRawBits()).put("basis", basis))
                }
            }
    }

    private fun readProView(json: JSONObject): NativeProViewContext {
        val hasViewport = json.has("viewport")
        require(json.length() == (if (hasViewport) 6 else 5))
        fun revision(key: String): Long = validRevision(when (val value = json.opt(key)) {
            is Int -> value.toLong()
            is Long -> value
            else -> throw IllegalArgumentException("Invalid Pro view revision.")
        })
        return NativeProViewContext(
            revision("workId"), revision("contentRevision"), revision("sourceRevision"),
            readProViewTarget(requireNotNull(json.optJSONObject("target"))),
            NativeProContextTool.valueOf(requireNotNull(json.opt("tool") as? String)),
            if (hasViewport) readProViewViewport(requireNotNull(json.optJSONObject("viewport"))) else null
        )
    }

    private fun readProViewTarget(json: JSONObject): NativeProViewTarget {
        val kind = json.opt("kind")
        if (kind == "none") {
            require(json.length() == 1)
            return NativeProViewTarget.None
        }
        require(json.length() == 2)
        val id = requireNotNull(json.opt("id") as? String)
        require(ProMath.validId(id))
        return when (kind) {
            "group" -> NativeProViewTarget.Group(id)
            "leaf" -> NativeProViewTarget.Leaf(id)
            else -> throw IllegalArgumentException("Invalid Pro view target.")
        }
    }

    private fun readProViewViewport(json: JSONObject): NativeProContextViewport {
        require(json.length() == 4)
        fun component(source: JSONObject, key: String): Float =
            Float.fromBits(requireNotNull(source.opt(key) as? Int))
        val basis = requireNotNull(json.optJSONObject("basis"))
        val hasSourceAspect = basis.has("sourceAspect")
        val hasSize = basis.has("size")
        require(basis.length() == 2 + (if (hasSourceAspect) 1 else 0) + (if (hasSize) 1 else 0))
        val sourceAspect = if (hasSourceAspect) component(basis, "sourceAspect").also {
            require(ProMath.validSourceAspect(it))
        } else null
        val size = if (hasSize) {
            val dimensions = requireNotNull(basis.optJSONObject("size"))
            require(dimensions.length() == 2)
            ProPixelSize(requireNotNull(dimensions.opt("width") as? Int),
                requireNotNull(dimensions.opt("height") as? Int))
        } else null
        val setup = ProCanvasSetup(
            ProAspect.valueOf(requireNotNull(basis.opt("aspect") as? String)),
            ProBackground.valueOf(requireNotNull(basis.opt("background") as? String)),
            sourceAspect, size
        )
        return NativeProContextViewport(component(json, "zoom"), component(json, "x"), component(json, "y"), setup)
    }

    private fun encodeProHistory(entry: ProHistoryEntry): JSONObject = JSONObject()
        .put("document", jsonRef(pro(entry.document)))
        .put("selected", selected(entry.selectedLayer, entry.document))
        .put("target", encodeTarget(entry.saveTarget))
        .apply { entry.resetDocument?.let { put("reset", jsonRef(pro(it))) } }

    private fun decodeProHistory(entry: JSONObject): ProHistoryEntry {
        val document = pro(readRef(entry.getJSONObject("document"), NativeWorkMode.PRO))
        return ProHistoryEntry(document, entry.optJSONObject("reset")?.let { pro(readRef(it, NativeWorkMode.PRO)) },
            selected(entry.getInt("selected"), document), decodeTarget(entry.getJSONObject("target")))
    }

    private fun selected(index: Int, doc: ProDocument): Int =
        index.coerceIn(0, doc.layers.lastIndex.coerceAtLeast(0))

    private fun encodeTarget(target: ProSaveTarget): JSONObject = JSONObject()
        .put("workId", validRevision(target.workId)).apply {
            target.name?.let { put("name", checkedKey(it)) }
            target.savedRef?.let { put("saved", namedRef(it, ProjectKind.PRO)) }
            target.nativeOwnerId?.let { put("owner", checkedKey(it)) }
        }

    private fun decodeTarget(json: JSONObject): ProSaveTarget = ProSaveTarget(
        validRevision(json.getLong("workId")), optionalKey(json, "name"),
        json.optJSONObject("saved")?.let { namedRef(it, ProjectKind.PRO) }, optionalKey(json, "owner")
    )

    private fun encodeLink(link: NativeWorkLink, profiled: Boolean): JSONObject = JSONObject().apply {
        if (profiled) put(LINK_SOURCE_PROFILE, requireNotNull(link.precisionProfile).token)
        link.ownedPlacementId?.let { put("placement", checkedKey(it)) }
        link.regularOrigin?.let { put("regular", keepRef(it, NativeWorkMode.REGULAR)) }
        link.proOrigin?.let { put("pro", keepRef(it, NativeWorkMode.PRO)) }
        link.derivative?.let {
            verifyDerivative(it)
            put("derivative", JSONObject().put("size", sizeJson(it.size)).put("sha", it.sha)
                .put("parent", keepRef(it.parent, NativeWorkMode.PRO)).put("bytes", it.bytes)
                .put("alpha", it.hasAlpha).apply {
                    it.precisionPng16?.let { reference ->
                        put(precisionDerivativeKey(reference.profile), ProPrecisionBridge.encodeIdentity(reference))
                    }
                })
        }
        link.regularInput?.let { put("input", sizeJson(it)) }
    }

    private fun originalProfile(link: JSONObject): RegularWorkingProfile =
        requireNotNull(RegularWorkingProfile.fromToken(link.get(LINK_SOURCE_PROFILE) as String))

    private fun decodeLink(
        json: JSONObject, precisionProfile: RegularWorkingProfile?, independentProfile: Boolean
    ): NativeWorkLink {
        require(independentProfile == json.has(LINK_SOURCE_PROFILE))
        return NativeWorkLink(
            optionalKey(json, "placement"),
            json.optJSONObject("regular")?.let { readRef(it, NativeWorkMode.REGULAR).also(::verifyRef) },
            json.optJSONObject("pro")?.let { readRef(it, NativeWorkMode.PRO).also(::verifyRef) },
            json.optJSONObject("derivative")?.let {
                val sha = checkedSha(it.getString("sha"))
                NativeDerivativeRef(files.derivativeUri(sha), readSize(it.getJSONObject("size")), sha,
                    readRef(it.getJSONObject("parent"), NativeWorkMode.PRO).also(::verifyRef),
                    it.getLong("bytes"), it.getBoolean("alpha"), decodePrecisionDerivative(it, precisionProfile, independentProfile))
                    .also(::verifyDerivative)
            },
            json.optJSONObject("input")?.let(::readSize),
            precisionProfile
        )
    }

    private fun decodePrecisionDerivative(
        value: JSONObject, profile: RegularWorkingProfile?, independentProfile: Boolean
    ): ProPrecisionPngRef? {
        val hasP3 = value.has(precisionDerivativeKey(RegularWorkingProfile.DISPLAY_P3))
        val hasSrgb = value.has(precisionDerivativeKey(RegularWorkingProfile.SRGB))
        if (profile == null) {
            require(!hasP3 && !hasSrgb)
            return null
        }
        val derivativeProfile = if (independentProfile) {
            require(hasP3 != hasSrgb)
            if (hasP3) RegularWorkingProfile.DISPLAY_P3 else RegularWorkingProfile.SRGB
        } else {
            require(hasP3 == (profile == RegularWorkingProfile.DISPLAY_P3) &&
                hasSrgb == (profile == RegularWorkingProfile.SRGB))
            profile
        }
        return ProPrecisionBridge.decodeIdentity(value.getJSONObject(precisionDerivativeKey(derivativeProfile)), derivativeProfile)
    }

    private fun precisionDerivativeKey(profile: RegularWorkingProfile): String = when (profile) {
        RegularWorkingProfile.DISPLAY_P3 -> "verifiedP3Png16"
        RegularWorkingProfile.SRGB -> "verifiedSrgbPng16"
    }

    private fun linkedPngProfile(version: Any): RegularWorkingProfile? = when (version) {
        DISPLAY_P3_PRECISION_LINK_VERSION, MANAGED_P3_PRECISION_LINK_VERSION -> RegularWorkingProfile.DISPLAY_P3
        SRGB_PRECISION_LINK_VERSION, MANAGED_SRGB_PRECISION_LINK_VERSION -> RegularWorkingProfile.SRGB
        else -> null
    }

    private fun admissionVersion(json: JSONObject): Any {
        val version = json.get("version")
        if (version != LAYERED_ASSIGNED_LINK_VERSION) {
            require(!json.has(LAYERED_BASE_VERSION))
            return version
        }
        val base = json.opt(LAYERED_BASE_VERSION)
        require(base is Int && isLayeredLinkVersion(base)) {
            "A layered assignment requires an integer native base version from 27 through 38."
        }
        return base
    }

    private fun isLayeredLinkVersion(version: Any): Boolean =
        version == LAYERED_PRECISION_LINK_VERSION || version == LAYERED_CONVERTED_LINK_VERSION ||
            version == LAYERED_EXTENDED_LINK_VERSION || version == LAYERED_DETAIL_LINK_VERSION ||
            version == LAYERED_MASK_LINK_VERSION || version == LAYERED_FEATHER_LINK_VERSION ||
            version == LAYERED_OWNED_MASK_LINK_VERSION || version == LAYERED_ISOLATED_GROUP_LINK_VERSION ||
            version == LAYERED_GROUP_MASK_LINK_VERSION || version == LAYERED_NESTED_GROUP_LINK_VERSION ||
            version == LAYERED_CLIP_LINK_VERSION || version == LAYERED_GROUP_CLIP_LINK_VERSION

    private fun separatesSourceProfile(version: Any): Boolean =
        version == PROFILED_PNG_LINK_VERSION || version == TIFF_LINK_VERSION || isLayeredLinkVersion(version)

    private fun managedPngLink(version: Any): Boolean =
        version == MANAGED_P3_PRECISION_LINK_VERSION || version == MANAGED_SRGB_PRECISION_LINK_VERSION

    /** The renderer publishes this record only after verifying its completed PNG. */
    fun recordLayeredDerivative(ref: NativeDerivativeRef): String {
        val binding = layeredDerivativeBinding(ref.parent, ref.sha)
        val sha = NativeWorkFiles.digest(binding)
        files.put(files.record(sha), binding, NativeWorkFiles.MAX_REGULAR_BYTES)
        return sha
    }

    fun layeredExportSources(parent: NativeRevisionRef, derivativeSha: String): List<ProLayer> {
        verifyLayeredDerivativeBinding(parent, derivativeSha)
        val document = pro(parent)
        require(ProPrecisionBridge.isLayeredPrecision(document))
        return document.layers
    }

    private fun verifyLayeredDerivativeBinding(parent: NativeRevisionRef, derivativeSha: String) {
        val binding = layeredDerivativeBinding(parent, derivativeSha)
        val sha = NativeWorkFiles.digest(binding)
        val record = files.record(sha)
        require(NativeWorkFiles.regular(record)) {
            "The rendered 16-bit image does not belong to this Pro revision."
        }
        files.verify(record, binding.size.toLong(), sha, NativeWorkFiles.MAX_REGULAR_BYTES)
        keptRecords += sha
    }

    private fun layeredDerivativeBinding(parent: NativeRevisionRef, derivativeSha: String): ByteArray {
        require(parent.mode == NativeWorkMode.PRO)
        return ("gz-layered-derivative-v1\n" + checkedSha(parent.sha) + "\n" + parent.bytes + "\n" +
            checkedSha(derivativeSha)).toByteArray(Charsets.US_ASCII)
    }

    fun verifyDerivative(ref: NativeDerivativeRef) {
        checkBridgeSize(ref.size)
        require(ref.parent.mode == NativeWorkMode.PRO && files.derivativeUri(ref.sha) == ref.uri)
        ref.precisionPng16?.let { reference ->
            val source = reference.source
            require(ref.hasAlpha && source.sha256 == ref.sha && source.bytes == ref.bytes && source.size == ref.size)
        }
        files.verify(files.derivative(ref.sha), ref.bytes, ref.sha, NativeWorkFiles.MAX_DERIVATIVE_BYTES)
        keptDerivatives += ref.sha
    }

    private fun keepRef(ref: NativeRevisionRef, mode: NativeWorkMode): JSONObject {
        require(ref.mode == mode)
        if (ref.sha !in keptRecords) verifyRef(ref)
        keptRecords += ref.sha
        return jsonRef(ref)
    }

    private fun verifyRef(ref: NativeRevisionRef) =
        files.verify(files.record(ref.sha), ref.bytes, ref.sha, max(ref.mode))

    fun regular(document: EditDocument): NativeRevisionRef = encodedRegular.getOrPut(document) {
        checkBudget()
        write(NativeWorkMode.REGULAR, EditDocumentCodec.encodeBounded(document).toByteArray(Charsets.UTF_8))
    }

    fun pro(document: ProDocument): NativeRevisionRef = encodedPro.getOrPut(document) {
        checkBudget()
        document.layers.filter { it.kind == ProLayerKind.IMAGE }.forEach { keepSource(sourceUri(it.uri)) }
        document.linkedFinishes.forEach(::keepFinish)
        ProRaster.validateLinkedGeometry(document, ::finishRecipe)
        val encoded = if (document.layers.isEmpty()) emptyPro(document).toString() else ProStore.encode(document)
        write(NativeWorkMode.PRO, encoded.toByteArray(Charsets.UTF_8))
    }

    private fun regular(ref: NativeRevisionRef): EditDocument = decodedRegular.getOrPut(ref.sha) {
        checkBudget()
        EditDocumentCodec.decode(read(ref)) ?: throw NativeWorkUnavailable()
    }

    fun pro(ref: NativeRevisionRef): ProDocument = decodedPro.getOrPut(ref.sha) {
        checkBudget()
        val source = read(ref)
        val value = if (source.startsWith("{\"empty\":true")) decodeEmptyPro(JSONObject(source))
            else ProStore.decode(source) ?: throw NativeWorkUnavailable()
        value.linkedFinishes.forEach(::keepFinish)
        ProRaster.validateLinkedGeometry(value, ::finishRecipe)
        value
    }

    private fun read(ref: NativeRevisionRef) =
        String(files.read(files.record(ref.sha), ref.bytes, max(ref.mode)), Charsets.UTF_8)

    private fun write(mode: NativeWorkMode, bytes: ByteArray): NativeRevisionRef {
        val sha = NativeWorkFiles.digest(bytes)
        if (keptRecords.add(sha)) files.put(files.record(sha), bytes, max(mode))
        return NativeRevisionRef(mode, sha, bytes.size.toLong())
    }

    private fun keepFinish(ref: ProLinkedFinishRef) {
        val file = files.record(ref.sha)
        if (keptRecords.add(ref.sha)) {
            if (!NativeWorkFiles.regular(file)) throw NativeWorkUnavailable()
            files.verify(file, file.length(), ref.sha, NativeWorkFiles.MAX_REGULAR_BYTES)
        }
        val derivative = files.derivative(ref.derivativeSha)
        if (!NativeWorkFiles.regular(derivative) || derivative.length() !in 1..NativeWorkFiles.MAX_DERIVATIVE_BYTES)
            throw NativeWorkUnavailable()
        keptDerivatives += ref.derivativeSha
        val parent = files.record(ref.proParentSha)
        if (!NativeWorkFiles.regular(parent) || parent.length() !in 1..NativeWorkFiles.MAX_PRO_BYTES)
            throw NativeWorkUnavailable()
        keptRecords += ref.proParentSha
    }

    fun finishRecipe(ref: ProLinkedFinishRef): EditDocument {
        val file = files.record(ref.sha)
        if (!NativeWorkFiles.regular(file)) throw NativeWorkUnavailable()
        return regular(NativeRevisionRef(NativeWorkMode.REGULAR, ref.sha, file.length()))
    }

    private fun keepSource(uri: Uri): String {
        files.derivativeSha(uri)?.let { sha ->
            val derivative = files.derivative(sha)
            if (!NativeWorkFiles.regular(derivative) || derivative.length() !in 1..NativeWorkFiles.MAX_DERIVATIVE_BYTES)
                throw NativeWorkUnavailable()
            keptDerivatives += sha
        }
        return sourceUri(uri.toString()).toString()
    }

    private fun emptyPro(doc: ProDocument): JSONObject = JSONObject().put("empty", true)
        .put("canvas", canvasJson(ProCanvasSetup.from(doc))).apply {
            require(doc.linkedFinishes.isEmpty() && doc.layerTree == null && doc.savedSelections.channels.isEmpty())
            require(doc.oraExternalText == null && doc.psdCopyright == null)
            doc.sourceCanvasSetup?.let { put("setup", canvasJson(it)) }
        }

    private fun decodeEmptyPro(json: JSONObject): ProDocument {
        require(!json.has("oraExternalText") && !json.has("psdCopyright") && !json.has("version"))
        val canvas = readCanvas(json.getJSONObject("canvas"))
        return ProDocument(aspect = canvas.aspect, background = canvas.background,
            sourceAspectRatio = canvas.sourceAspectRatio, canvasSize = canvas.canvasSize,
            sourceCanvasSetup = json.optJSONObject("setup")?.let(::readCanvas))
    }

    private fun canvasJson(value: ProCanvasSetup): JSONObject = JSONObject().put("aspect", value.aspect.name)
        .put("background", value.background.name).apply {
            value.sourceAspectRatio?.let { put("sourceAspect", it.toDouble()) }
            value.canvasSize?.let { put("size", sizeJson(it)) }
        }

    private fun readCanvas(json: JSONObject): ProCanvasSetup = ProCanvasSetup(
        ProAspect.valueOf(json.getString("aspect")), ProBackground.valueOf(json.getString("background")),
        if (json.has("sourceAspect")) json.getDouble("sourceAspect").toFloat().also {
            require(ProMath.validSourceAspect(it))
        } else null,
        json.optJSONObject("size")?.let(::readSize)
    )

    private fun <T> history(
        undo: List<T>, redo: List<T>, limit: Int, encode: (T) -> JSONObject
    ): JSONObject {
        if (undo.size + redo.size > limit) throw NativeWorkLimit()
        return JSONObject().put("undo", JSONArray(undo.map(encode))).put("redo", JSONArray(redo.map(encode)))
    }

    private fun <T> readHistory(
        json: JSONObject, limit: Int, decode: (JSONObject) -> T
    ): Pair<List<T>, List<T>> {
        val undo = json.getJSONArray("undo")
        val redo = json.getJSONArray("redo")
        if (undo.length() + redo.length() > limit) throw NativeWorkLimit()
        return List(undo.length()) { decode(undo.getJSONObject(it)) } to
            List(redo.length()) { decode(redo.getJSONObject(it)) }
    }

    companion object {
        private const val VERSION = 1
        private const val PNG_PRECISION_VERSION = 2
        private const val DNG_PRECISION_VERSION = 3
        private const val TIFF_PRECISION_VERSION = 4
        private const val HDR_FLOAT_VERSION = 5
        private const val FOCUS_FLOAT_VERSION = 6
        private const val PANORAMA_FLOAT_VERSION = 7
        private const val NIKON_D1H_NEF_VERSION = 8
        private const val NIKON_D2H_NEF_VERSION = 9
        private const val CANON_350D_CR2_VERSION = 10
        private const val CANON_450D_CR2_VERSION = 11
        private const val CANON_400D_CR2_VERSION = 12
        private const val CANON_40D_CR2_VERSION = 13
        private const val REC2020_PQ_PNG16_VERSION = 14
        private const val CANON_30D_CR2_VERSION = 15
        private const val CANON_1000D_CR2_VERSION = 16
        private const val ASSIGNED_PNG_PRECISION_VERSION = 17
        private const val CANON_20D_CR2_VERSION = 18
        private const val ASSIGNED_TIFF_PRECISION_VERSION = 19
        private const val DISPLAY_P3_PRECISION_LINK_VERSION = 20
        private const val SRGB_PRECISION_LINK_VERSION = 21
        private const val MANAGED_P3_PRECISION_LINK_VERSION = 22
        private const val MANAGED_SRGB_PRECISION_LINK_VERSION = 23
        private const val PROFILED_PNG_LINK_VERSION = 24
        private const val TIFF_LINK_VERSION = 25
        private const val SONY_A7S_III_ARW_VERSION = 26
        private const val LAYERED_PRECISION_LINK_VERSION = 27
        private const val LAYERED_CONVERTED_LINK_VERSION = 28
        private const val LAYERED_EXTENDED_LINK_VERSION = 29
        private const val LAYERED_DETAIL_LINK_VERSION = 30
        private const val LAYERED_MASK_LINK_VERSION = 31
        private const val LAYERED_FEATHER_LINK_VERSION = 32
        private const val LAYERED_OWNED_MASK_LINK_VERSION = 33
        private const val LAYERED_ISOLATED_GROUP_LINK_VERSION = 34
        private const val LAYERED_GROUP_MASK_LINK_VERSION = 35
        private const val LAYERED_NESTED_GROUP_LINK_VERSION = 36
        private const val LAYERED_CLIP_LINK_VERSION = 37
        private const val LAYERED_GROUP_CLIP_LINK_VERSION = 38
        private const val CANON_500D_CR2_VERSION = 39
        private const val LAYERED_ASSIGNED_LINK_VERSION = 40
        private const val LAYERED_BASE_VERSION = "layeredBaseVersion"
        private const val LINK_SOURCE_PROFILE = "sourceProfile"
        private const val PRECISION_SOURCE = "precisionSource"
        private const val ORDINARY_ORIGINAL_PROOF = "ordinaryOriginalProof"
        private const val PRECISION_FORMAT = "format"
        private const val ASSIGNED_SOURCE_PROFILE = "assignedSourceProfile"
        private const val MAX_KEY = 200
        // EditHistory already retains forty completed Regular transactions.
        private const val REGULAR_HISTORY = 40
        const val NAMED_TAG = "gzNativeWork"
        const val NAMED_PREFIX = "{\"gzNativeWork\":1,\"manifest\":\""
        private val namedLength = NAMED_PREFIX.length + 64 + 2

        fun namedBytes(ref: NativeManifestRef): ByteArray =
            (NAMED_PREFIX + checkedSha(ref.sha) + "\"}").toByteArray(Charsets.US_ASCII)

        fun namedManifest(json: JSONObject): NativeManifestRef? =
            if (json.length() == 2 && json.optInt(NAMED_TAG) == VERSION)
                NativeManifestRef(checkedSha(json.getString("manifest")))
            else null

        fun peekManifest(file: File): NativeManifestRef? {
            if (!NativeWorkFiles.regular(file) || file.length() != namedLength.toLong()) return null
            val bytes = file.readBytes()
            if (bytes.size != namedLength) return null
            val text = String(bytes, Charsets.US_ASCII)
            return if (text.startsWith(NAMED_PREFIX)) namedManifest(JSONObject(text)) else null
        }

        fun encodeFinish(ref: ProLinkedFinishRef): JSONObject {
            checkBridgeSize(ref.input)
            checkBridgeSize(ref.output)
            return JSONObject().put("sha", checkedSha(ref.sha)).put("input", sizeJson(ref.input))
                .put("output", sizeJson(ref.output)).put("parent", checkedSha(ref.proParentSha))
                .put("derivative", checkedSha(ref.derivativeSha))
        }

        fun decodeFinish(json: JSONObject): ProLinkedFinishRef = ProLinkedFinishRef(
            checkedSha(json.getString("sha")), readSize(json.getJSONObject("input")),
            readSize(json.getJSONObject("output")), checkedSha(json.getString("parent")),
            checkedSha(json.getString("derivative"))
        ).also { checkBridgeSize(it.input); checkBridgeSize(it.output) }

        fun sizeJson(size: ProPixelSize) = JSONObject().put("width", size.width).put("height", size.height)
        fun readSize(json: JSONObject) = ProPixelSize(json.getInt("width"), json.getInt("height"))

        fun checkBridgeSize(size: ProPixelSize) {
            if (size.edge > NativeWorkFiles.MAX_DERIVATIVE_EDGE ||
                size.pixelCount > NativeWorkFiles.MAX_DERIVATIVE_PIXELS) throw NativeWorkLimit()
        }

        fun checkedSha(raw: String): String = raw.also { require(NativeWorkFiles.validSha(it)) }
        fun checkedKey(raw: String): String = raw.also { require(it.length in 1..MAX_KEY) }
        fun optionalKey(json: JSONObject, key: String): String? =
            if (json.has(key)) checkedKey(json.getString(key)) else null
        fun validRevision(value: Long): Long = value.also { require(it >= 0) }

        private fun sourceUri(value: String): Uri {
            require(value.length in 1..4096)
            return Uri.parse(value).also { require(it.scheme == "content" && !it.authority.isNullOrBlank()) }
        }

        private fun max(mode: NativeWorkMode): Long =
            if (mode == NativeWorkMode.REGULAR) NativeWorkFiles.MAX_REGULAR_BYTES else NativeWorkFiles.MAX_PRO_BYTES

        private fun jsonRef(ref: NativeRevisionRef) = JSONObject().put("sha", checkedSha(ref.sha)).put("bytes", ref.bytes)

        private fun readRef(json: JSONObject, mode: NativeWorkMode): NativeRevisionRef =
            NativeRevisionRef(mode, checkedSha(json.getString("sha")), json.getLong("bytes").also {
                require(it in 1..max(mode))
            })

        private fun namedRef(ref: NamedProjectRef, kind: ProjectKind): JSONObject {
            require(ref.kind == kind)
            return JSONObject().put("id", checkedKey(ref.id)).put("name", checkedKey(ref.name))
                .put("version", checkedSha(ref.version))
        }

        private fun namedRef(json: JSONObject, kind: ProjectKind): NamedProjectRef = NamedProjectRef(
            kind, checkedKey(json.getString("id")), checkedKey(json.getString("name")), checkedSha(json.getString("version"))
        )
    }
}
