package com.greenezone.gzphotoeditor.editor

import android.net.Uri
import java.util.UUID

/** Immutable content pointer embedded in a named project record. */
data class NativeManifestRef(val sha: String)

/** The native recipe and exact bridge frame contributing one Regular finish. */
data class ProLinkedFinishRef(
    val sha: String,
    val input: ProPixelSize,
    val output: ProPixelSize,
    val proParentSha: String,
    val derivativeSha: String
)

internal enum class NativeWorkMode { REGULAR, PRO }

internal enum class RegularPrecisionFormat { PNG16, DNG, TIFF16, HDR_FLOAT, FOCUS_FLOAT, PANORAMA_FLOAT, NIKON_D1H_NEF, NIKON_D2H_NEF, CANON_350D_CR2, CANON_450D_CR2, CANON_400D_CR2, CANON_40D_CR2, REC2020_PQ_PNG16, CANON_30D_CR2, CANON_1000D_CR2, CANON_20D_CR2, SONY_A7S_III_ARW, CANON_500D_CR2 }

internal data class NativeWorkRef(val id: String, val revision: Long)

internal data class NativeRevisionRef(val mode: NativeWorkMode, val sha: String, val bytes: Long)

internal data class NativeDerivativeRef(
    val uri: Uri,
    val size: ProPixelSize,
    val sha: String,
    val parent: NativeRevisionRef,
    val bytes: Long,
    val hasAlpha: Boolean,
    val precisionPng16: ProPrecisionPngRef? = null
)

internal enum class NativeRegularStrokeMode { MOVE, TRANSFORM }

internal data class NativeRegularDrawState(
    val color: Int,
    val thickness: Float,
    val opacity: Float,
    val eraser: Boolean,
    val strokeMode: NativeRegularStrokeMode? = null
) {
    init {
        require(thickness.isFinite() && thickness > 0f && opacity in 0f..1f)
        require(!eraser || strokeMode == null)
    }
}

internal sealed interface NativeRegularDevelopTarget {
    data class Slider(val name: String) : NativeRegularDevelopTarget

    data class Mixer(val band: ColorBand, val axis: Int) : NativeRegularDevelopTarget {
        init {
            require(axis in 0..2)
        }
    }

    data class Curve(val channel: CurveChannel, val knot: Int) : NativeRegularDevelopTarget {
        init {
            require(knot in CurveMath.identity.values.indices)
        }
    }
}

internal enum class DevelopControl(val label: String) {
    EXPOSURE("Exposure"),
    DISTORTION("Distortion"),
    RED("Red fringe"),
    BLUE("Blue fringe"),
    LIGHT("Vignette"),
    LUMINANCE_NOISE("Luminance noise"), COLOR_NOISE("Color noise"), SHARPEN("Sharpen"), TEXTURE("Texture"),
    UPRIGHT("Upright"), HORIZONTAL_UPRIGHT("Horizontal Upright"), STRAIGHTEN("Straighten"),
    WARMTH("Warmth"), TINT("Tint"), CONTRAST("Contrast"), HIGHLIGHTS("Highlights"), SHADOWS("Shadows"),
    WHITES("Whites"), BLACKS("Blacks"), GAMMA("Gamma"), SATURATION("Saturation"), COLOR_GRADE("Color grade")
}

/** The settled viewing controls of a standalone Regular working draft. */
internal data class NativeRegularViewport(
    val tool: String,
    val zoom: Float,
    val panX: Float,
    val panY: Float,
    val selectedStickerId: UUID? = null,
    val selectedObjectIndex: Int? = null,
    val draw: NativeRegularDrawState? = null,
    val developTarget: NativeRegularDevelopTarget? = null,
    val cropAdjustment: CropAdjustment? = null,
    val precisionControl: DevelopControl? = null,
    val frameControl: RegularFrameControl? = null
) {
    init {
        require(selectedObjectIndex == null || selectedObjectIndex >= 0)
        require(cropAdjustment == null || tool == "CROP")
        require(frameControl == null || tool == "FRAMES")
        require(tool.length in 1..32 && tool.all { it in 'A'..'Z' || it in '0'..'9' || it == '_' })
        require(zoom in 1f..MAX_ZOOM)
        val panLimit = (zoom - 1f) / 2f
        require(panX in -panLimit..panLimit && panY in -panLimit..panLimit)
    }

    companion object {
        const val MAX_ZOOM = 6f
    }
}

internal data class NativeRegularState(
    val ownerId: String,
    val sourceId: String,
    val sourceRevision: Long,
    val contentRevision: Long,
    val uri: Uri,
    val document: EditDocument,
    val entry: EditDocument,
    val clean: EditDocument,
    val reset: EditDocument,
    val history: EditHistory,
    val savedRef: NamedProjectRef?,
    val precision: RegularPrecisionSource.Identity? = null,
    val precisionFormat: RegularPrecisionFormat = RegularPrecisionFormat.PNG16,
    val viewport: NativeRegularViewport? = null,
    val ordinaryOriginalProof: ProMaskSourceRef? = null
) {
    init {
        require(ordinaryOriginalProof == null || precision == null) {
            "An ordinary original proof requires an ordinary photo."
        }
        require(precision != null || precisionFormat == RegularPrecisionFormat.PNG16) {
            "A typed native state requires a verified precision source."
        }
        require(viewport?.precisionControl == null || precision != null) {
            "A precision Develop control requires a verified precision source."
        }
        require(precision == null || precision.matchesFormat(precisionFormat)) {
            "The verified precision source does not match this format."
        }
        val recipes = sequenceOf(document, entry, clean, reset) + history.undo.asSequence() + history.redo.asSequence()
        require(precision != null || recipes.all {
            it.precisionPerspective.straighten == 0f && it.precisionWhiteBalance.isNeutral &&
                it.precisionTone.isNeutral && it.precisionCurve.isNeutral && it.precisionSaturation.isNeutral &&
                it.precisionComponentCurves.isNeutral && it.precisionColorMixer.isNeutral
        }) {
            "High-bit adjustments require a verified precision source."
        }
        require(recipes.mapNotNull { it.precisionLens.calibrationProfile }
            .all { it.matchesSource(precisionFormat, precision) }) {
            "The lens calibration requires a matching verified precision source."
        }
    }
}

internal sealed interface NativeProViewTarget {
    data class Group(val id: String) : NativeProViewTarget
    data class Leaf(val id: String) : NativeProViewTarget
    data object None : NativeProViewTarget
}

internal enum class NativeProContextTool { LAYERS, MASK, PIXEL, MOVE_X }

internal data class NativeProContextViewport(
    val zoom: Float, val x: Float, val y: Float, val basis: ProCanvasSetup
)

/** A settled working view belongs only to the exact committed work and source revisions. */
internal data class NativeProViewContext(
    val workId: Long,
    val contentRevision: Long,
    val sourceRevision: Long,
    val target: NativeProViewTarget,
    val tool: NativeProContextTool,
    val viewport: NativeProContextViewport? = null,
    val selectionUnavailable: Boolean = false
) {
    fun normalizedFor(
        document: ProDocument, workId: Long, contentRevision: Long, sourceRevision: Long
    ): NativeProViewContext {
        val current = this.workId == workId && this.contentRevision == contentRevision &&
            this.sourceRevision == sourceRevision
        val validTarget = when (val selected = target) {
            is NativeProViewTarget.Group -> tool != NativeProContextTool.MOVE_X &&
                document.layerTree?.node(selected.id) is ProLayerNode.Group
            is NativeProViewTarget.Leaf -> {
                val index = document.indexOfLayerId(selected.id)
                if (tool == NativeProContextTool.MOVE_X) {
                    val layer = document.layers.getOrNull(index)
                    layer != null && layer.kind == ProLayerKind.IMAGE && layer.visible && layer.opacity > 0f &&
                        document.layerTree?.canEdit(selected.id) != false
                } else {
                    index >= 0
                }
            }
            NativeProViewTarget.None -> tool == NativeProContextTool.LAYERS && viewport == null
        }
        val validViewport = viewport == null || (document.layers.isNotEmpty() &&
            viewport.zoom in 1f..12f && viewport.x in 0f..1f && viewport.y in 0f..1f &&
            viewport.basis == ProCanvasSetup.from(document))
        return if (current && validTarget && validViewport) this
        else neutral(workId, contentRevision, sourceRevision).copy(selectionUnavailable = true)
    }

    companion object {
        fun neutral(workId: Long, contentRevision: Long, sourceRevision: Long) =
            NativeProViewContext(workId, contentRevision, sourceRevision,
                NativeProViewTarget.None, NativeProContextTool.LAYERS)
    }
}

internal data class NativeProState(
    val ownerId: String,
    val document: ProDocument,
    val documentEstablished: Boolean,
    val contentRevision: Long,
    val sourceRevision: Long,
    val selectedLayer: Int,
    val saveTarget: ProSaveTarget,
    val nextWorkId: Long,
    val entry: ProDocument?,
    val reset: ProDocument?,
    val baselines: Map<Long, ProWorkBaseline>,
    val history: ProHistory,
    val settledContext: NativeProViewContext? = null
)

internal data class NativeWorkLink(
    val ownedPlacementId: String? = null,
    val regularOrigin: NativeRevisionRef? = null,
    val proOrigin: NativeRevisionRef? = null,
    val derivative: NativeDerivativeRef? = null,
    val regularInput: ProPixelSize? = null,
    val precisionProfile: RegularWorkingProfile? = null
) {
    val isLayeredPrecision: Boolean
        get() = ownedPlacementId == null && precisionProfile != null && derivative?.precisionPng16 != null
}

internal data class NativeWorkState(
    val id: String,
    val mode: NativeWorkMode,
    val regular: NativeRegularState?,
    val pro: NativeProState?,
    val link: NativeWorkLink?
)

internal data class NativeWorkPrepared(
    val manifest: NativeManifestRef,
    val state: NativeWorkState,
    val proSelectionUnavailable: Boolean = false
) {
    fun stateForInstall(): NativeWorkState {
        if (!proSelectionUnavailable) return state
        val pro = requireNotNull(state.pro)
        val view = requireNotNull(pro.settledContext)
        return state.copy(pro = pro.copy(settledContext = view.copy(selectionUnavailable = true)))
    }
}

internal data class NativeWorkSummary(
    val ref: NativeWorkRef,
    val mode: NativeWorkMode,
    val recoverableModes: Set<NativeWorkMode>
)

internal data class NativeWorkCatalog(
    val revision: Long = 0,
    val active: NativeWorkSummary? = null,
    val drafts: List<NativeWorkSummary> = emptyList(),
    val retiredOwnerIds: Set<String> = emptySet(),
    val route: NativeWorkMode? = null
)

internal data class NativeWorkLoaded(val ref: NativeWorkRef, val state: NativeWorkState)

internal sealed interface NativeWorkResult<out T> {
    data class Ok<T>(val value: T) : NativeWorkResult<T>
    data class Failed(val reason: NativeWorkFailure) : NativeWorkResult<Nothing>
}

internal enum class NativeWorkFailure { STALE, UNAVAILABLE, INVALID, LIMIT, STORAGE }
