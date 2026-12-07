package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProGroupMask
import com.greenezone.gzphotoeditor.editor.ProGroupMaskPlacement
import com.greenezone.gzphotoeditor.editor.ProGroupMaskPhotoRange
import com.greenezone.gzphotoeditor.editor.ProLayer
import com.greenezone.gzphotoeditor.editor.ProLayerNode
import com.greenezone.gzphotoeditor.editor.ProLayerPrecision
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.ProStore
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class ProGroupMaskPhotoCopy(
    val document: ProDocument,
    val groupId: String,
    val photoId: String,
    val ownsTarget: () -> Boolean,
    val applyMask: (ProGroupMask) -> Boolean
)

internal class ProGroupMaskCopyState {
    var request by mutableStateOf<ProGroupMaskPhotoCopy?>(null)
        private set

    fun start(next: ProGroupMaskPhotoCopy) {
        if (request == null) request = next
    }

    fun owns(expected: ProGroupMaskPhotoCopy): Boolean = request === expected && expected.ownsTarget()

    fun clear() {
        request = null
    }

    fun clear(expected: ProGroupMaskPhotoCopy) {
        if (request === expected) clear()
    }
}

internal class ProGroupMaskWorkspaceControls(
    val updateMask: ((ProGroupMask?) -> ProGroupMask?) -> Unit,
    val requestPhotoCopy: (ProLayer) -> Unit,
    val report: (String) -> Unit,
    val densityDraft: Int?,
    val changeDensity: (Int) -> Unit,
    val finishDensity: () -> Unit,
    val painting: Boolean,
    val brush: ProEditableMaskBrush,
    val togglePainting: () -> Unit,
    val changeBrush: (ProEditableMaskBrush) -> Unit,
    val view: ProEditableMaskView,
    val canInspect: Boolean,
    val changeView: (ProEditableMaskView) -> Unit
)

/** The group Mask deck owns its copy effect. The workspace retains the canvas gesture owners. */
@Composable
internal fun ProGroupMaskWorkspace(
    group: ProLayerNode.Group,
    document: ProDocument,
    artboardSize: Pair<Int, Int>,
    available: Boolean,
    copyState: ProGroupMaskCopyState,
    controls: ProGroupMaskWorkspaceControls,
    ownsBasePosition: () -> Boolean
) {
    val context = LocalContext.current
    val unlocked = document.layerTree?.canEdit(group.id) == true
    val supportsGroupMask = ProLayerPrecision.canEditGroupMask(document, group)
    val displayedCopy = copyState.request
    LaunchedEffect(displayedCopy) {
        val request = displayedCopy ?: return@LaunchedEffect
        try {
            if (!copyState.owns(request)) return@LaunchedEffect
            val mask = withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                ProGroupMaskPhotoRange.prepare(context, request.document, request.groupId, request.photoId) {
                    job.ensureActive()
                }
            }
            if (!copyState.owns(request)) return@LaunchedEffect
            controls.report(if (request.applyMask(mask)) {
                "Refined photo range copied to this group mask."
            } else "This project cannot store another group mask edit.")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (declined: ProGroupMaskPhotoRange.Declined) {
            if (copyState.owns(request)) controls.report(requireNotNull(declined.message))
        } catch (_: ProStore.ProjectTooLarge) {
            if (copyState.owns(request)) controls.report("This project cannot store another group mask edit.")
        } catch (_: OutOfMemoryError) {
            if (copyState.owns(request)) controls.report("There is not enough memory to copy this mask.")
        } catch (_: Exception) {
            if (copyState.owns(request)) controls.report("The refined range could not be copied. The group mask was kept.")
        } finally {
            copyState.clear(request)
        }
    }

    fun newGroupMask() = ProGroupMask(UUID.randomUUID().toString(), group.id,
        document.canvasSize ?: ProPixelSize(artboardSize.first, artboardSize.second))

    ProGroupMaskPanel(
        groupId = group.id,
        groupName = group.name,
        mask = group.mask,
        savedSelections = document.savedSelections,
        photoRanges = remember(document, group.id) { ProGroupMaskPhotoRange.sources(document, group.id) },
        copyingPhotoRange = displayedCopy != null,
        onCopyPhotoRange = controls.requestPhotoCopy,
        onCancelPhotoRangeCopy = {
            if (displayedCopy != null && copyState.owns(displayedCopy)) copyState.clear(displayedCopy)
        },
        enabled = available && unlocked && supportsGroupMask && displayedCopy == null,
        onCreateRevealed = { controls.updateMask { it ?: newGroupMask() } },
        onApplySelection = { id ->
            val recipe = document.savedSelections.channels.firstOrNull { it.id == id }?.selection
            if (recipe != null) controls.updateMask { (it ?: newGroupMask()).copy(selection = recipe, pixelBase = null) }
        },
        ownsBasePosition = ownsBasePosition,
        onSetBasePosition = { expected, left, top ->
            val base = expected.pixelBase
            if (base != null && left in 0..(expected.artboard.width - base.plane.size.width) &&
                top in 0..(expected.artboard.height - base.plane.size.height)) {
                controls.updateMask { current ->
                    if (current === expected) expected.copy(pixelBase = base.copy(left = left, top = top)) else current
                }
            }
        },
        onSetPosition = { expected, x, y, scalePercent, rotationHundredths ->
            val size = expected.artboard
            val previous = expected.placement
            if (x in -size.width.toDouble()..size.width.toDouble() &&
                y in -size.height.toDouble()..size.height.toDouble() &&
                scalePercent in ProGroupMaskPlacement.MIN_SCALE_PERCENT..ProGroupMaskPlacement.MAX_SCALE_PERCENT &&
                rotationHundredths in ProGroupMaskPlacement.MIN_ROTATION_HUNDREDTHS..ProGroupMaskPlacement.MAX_ROTATION_HUNDREDTHS
            ) {
                val nextX = if (x == previous.x * size.width) previous.x else x / size.width
                val nextY = if (y == previous.y * size.height) previous.y else y / size.height
                controls.updateMask { current ->
                    if (current === expected) {
                        expected.copy(placement = previous.copy(x = nextX, y = nextY,
                            scalePercent = scalePercent, rotationHundredths = rotationHundredths))
                    } else current
                }
            }
        },
        onToggleLink = { expected ->
            controls.updateMask { current ->
                if (current === expected) expected.copy(placement = expected.placement.copy(linked = !expected.placement.linked))
                else current
            }
        },
        onRefine = { expected, step, radius ->
            controls.updateMask { current ->
                if (current === expected) expected.withEdgeRefinement(step, radius) else current
            }
        },
        onSetEnabled = { enabled -> controls.updateMask { it?.copy(enabled = enabled) } },
        onInvert = { controls.updateMask { it?.copy(inverted = !it.inverted) } },
        onDensityChange = controls.changeDensity,
        onDensityFinished = controls.finishDensity,
        onRemove = { controls.updateMask { null } },
        densityDraft = controls.densityDraft,
        painting = controls.painting,
        canPaint = group.opacity > 0f,
        brush = controls.brush,
        onTogglePainting = controls.togglePainting,
        onBrushChange = controls.changeBrush,
        view = controls.view,
        canInspect = available && controls.canInspect && displayedCopy == null,
        onView = controls.changeView
    )
    if (!unlocked) {
        Text("Unlock this group in Layers to edit its mask.", color = EditorMuted,
            modifier = Modifier.padding(horizontal = 12.dp))
    } else if (!supportsGroupMask) {
        Text("Reset photo perspective in this group before adding a group mask.", color = EditorMuted,
            modifier = Modifier.padding(horizontal = 12.dp))
    }
}
