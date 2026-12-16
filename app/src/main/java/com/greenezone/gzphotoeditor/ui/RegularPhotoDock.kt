package com.greenezone.gzphotoeditor.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.greenezone.gzphotoeditor.editor.CropAdjustment
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.Look
import com.greenezone.gzphotoeditor.editor.PrivacyKind
import com.greenezone.gzphotoeditor.editor.RegularFrameControl
import com.greenezone.gzphotoeditor.editor.SavedLooks
import com.greenezone.gzphotoeditor.editor.TextVerticalAlignment

internal class RegularDockState(
    val tab: EditTab,
    val document: EditDocument,
    val original: Bitmap?,
    val thumbnails: List<Bitmap>,
    val savedLooks: List<Look>,
    val activeLook: String,
    val busy: Boolean,
    val privacyIndex: Int,
    val isStandalone: Boolean,
    val showHistogram: Boolean,
    val creativeTool: CreativeToolState,
    val cropSize: Pair<Int, Int>?,
    val lookSource: Uri? = null,
    val frameOwnerRevision: Pair<String, Long>? = null,
    val mixerTarget: MixerTarget? = null,
    val developTarget: DevelopDockTarget? = null,
    val frameControl: RegularFrameControl? = null,
    val cropAdjustment: CropAdjustment? = null,
    val savedLookRevision: Long = SavedLooks.revisions.value,
    val curveGestureEpoch: Long? = null
)

internal class RegularDockActions(
    val onTab: (EditTab) -> Unit,
    val onSelectPrivacy: (Int) -> Unit,
    val onAddPrivacy: (PrivacyKind) -> Unit,
    val onDeletePrivacy: () -> Unit,
    val onUndoPrivacyStroke: () -> Unit,
    val onClearPrivacy: () -> Unit,
    val onCommit: (EditDocument) -> Unit,
    val onSlide: (EditDocument) -> Unit,
    val onSlideFinished: () -> Unit,
    val onSelectLook: (String, Grade) -> Unit,
    val onAutoTone: (() -> Boolean) -> Unit,
    val onAutoWB: (() -> Boolean) -> Unit,
    val onSaveLook: () -> Unit,
    val onSaveProject: () -> Unit,
    val onProjects: () -> Unit,
    val onOpen: () -> Unit,
    val onCollage: () -> Unit,
    val onCreativeTool: (CreativeToolState) -> Unit,
    val onNewText: () -> Unit,
    val onEditText: () -> Unit,
    val onHistogram: () -> Unit,
    val onCommitAndSelect: (EditDocument, CreativeToolState) -> Unit,
    val onAddSticker: () -> Unit = {},
    val onSavedLooksChanged: () -> Unit = {},
    val onParagraphAlignment: ((Int, TextVerticalAlignment) -> Unit)? = null,
    val ownsDevelopReset: (() -> Boolean)? = null,
    val onDevelopControlTargetChange: (() -> Boolean)? = null,
    val onMixerTarget: ((MixerTarget) -> Unit)? = null,
    val onDevelopTarget: ((DevelopDockTarget) -> Unit)? = null,
    val onFrameControl: ((RegularFrameControl) -> Unit)? = null,
    val onCropAdjustment: ((CropAdjustment) -> Unit)? = null,
    val ownsCaptionNumericGesture: ((EditDocument, EditDocument?) -> Boolean)? = null
)

@Composable
internal fun RegularPhotoDock(state: RegularDockState, actions: RegularDockActions) {
    val (cropWidth, cropHeight) = state.cropSize ?: (1 to 1)
    val histogram = actions.onHistogram.takeIf { state.showHistogram }
    val context = LocalContext.current
    var showLookFiles by remember(context, state.lookSource) { mutableStateOf(false) }
    if (showLookFiles && state.tab == EditTab.LOOKS) {
        RegularLookFilesDialog(state.savedLooks, state.lookSource, onLibraryChanged = actions.onSavedLooksChanged,
            onClose = { showLookFiles = false }, savedLookRevision = state.savedLookRevision)
    }
    EditorDock(
        tab = state.tab,
        onTab = actions.onTab,
        document = state.document,
        original = state.original,
        thumbnails = state.thumbnails,
        savedLooks = state.savedLooks,
        activeLook = state.activeLook,
        busy = state.busy,
        selectedPrivacyIndex = state.privacyIndex,
        onSelectPrivacy = actions.onSelectPrivacy,
        onAddPrivacy = actions.onAddPrivacy,
        onDeletePrivacy = actions.onDeletePrivacy,
        onUndoPrivacyStroke = actions.onUndoPrivacyStroke,
        onClearPrivacy = actions.onClearPrivacy,
        onCommit = actions.onCommit,
        onSlide = actions.onSlide,
        onSlideFinished = actions.onSlideFinished,
        onSelectLook = actions.onSelectLook,
        onAutoTone = actions.onAutoTone,
        onAutoWB = actions.onAutoWB,
        onSaveLook = actions.onSaveLook,
        onSaveProject = actions.onSaveProject,
        onProjects = actions.onProjects,
        onOpen = actions.onOpen,
        onCollage = actions.onCollage,
        showCollage = state.isStandalone,
        creativeTool = state.creativeTool,
        onCreativeTool = actions.onCreativeTool,
        onNewText = actions.onNewText,
        onEditText = actions.onEditText,
        cropImageWidth = cropWidth,
        cropImageHeight = cropHeight,
        onHistogram = histogram,
        onCommitAndSelect = actions.onCommitAndSelect,
        onAddSticker = actions.onAddSticker,
        onParagraphAlignment = actions.onParagraphAlignment,
        onSavedLookFiles = { showLookFiles = true },
        ownsDevelopReset = actions.ownsDevelopReset,
        onDevelopControlTargetChange = actions.onDevelopControlTargetChange,
        frameOwnerRevision = state.frameOwnerRevision,
        mixerTarget = state.mixerTarget,
        onMixerTarget = actions.onMixerTarget,
        developTarget = state.developTarget,
        onDevelopTarget = actions.onDevelopTarget,
        frameControl = state.frameControl,
        onFrameControl = actions.onFrameControl,
        cropAdjustment = state.cropAdjustment,
        onCropAdjustment = actions.onCropAdjustment,
        // A Collage child opts in through its retained Develop target.
        allowEdgeLightening = state.isStandalone || actions.onDevelopTarget != null,
        curveGestureEpoch = state.curveGestureEpoch,
        ownsCaptionNumericGesture = actions.ownsCaptionNumericGesture
    )
}
