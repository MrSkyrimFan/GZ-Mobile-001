package com.greenezone.gzphotoeditor.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greenezone.gzphotoeditor.editor.ProPolygonSelectionDraft
import com.greenezone.gzphotoeditor.editor.ProSelectionPoint

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProPolygonSelectionPanel(
    vertexCount: Int,
    error: String?,
    enabled: Boolean,
    onFinish: () -> Unit,
    onUndo: () -> Unit,
    onCancel: () -> Unit
) {
    Text("Tap the canvas to place each vertex. Finish joins the last point to the first.",
        color = EditorMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp))
    Text(if (vertexCount == 1) "1 vertex" else "$vertexCount vertices",
        color = EditorWhite, modifier = Modifier.padding(horizontal = 12.dp).testTag("pro-polygon-vertex-count"))
    if (error != null) Text(error, color = EditorMuted, fontSize = 12.sp,
        modifier = Modifier.padding(horizontal = 12.dp).testTag("pro-polygon-error"))
    FlowRow(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(enabled = enabled && vertexCount >= 3, onClick = onFinish,
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-polygon-finish")) { Text("Finish polygon") }
        TextButton(enabled = enabled && vertexCount > 0, onClick = onUndo,
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-polygon-undo")) { Text("Undo vertex") }
        TextButton(onClick = onCancel,
            modifier = Modifier.heightIn(min = 48.dp).testTag("pro-polygon-cancel")) { Text("Cancel polygon") }
    }
}

internal fun drawPolygonVertices(
    canvas: Canvas, vertices: List<ProSelectionPoint>, width: Int, height: Int, dp: Float
) {
    if (vertices.isEmpty() || !dp.isFinite() || dp <= 0f || vertices.size > ProPolygonSelectionDraft.MAX_VERTICES) return
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xfffae082.toInt()
        style = Paint.Style.STROKE
        strokeWidth = dp * 2f
    }
    val path = Path()
    for ((index, point) in vertices.withIndex()) {
        val x = (point.x * width).toFloat()
        val y = (point.y * height).toFloat()
        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    canvas.drawPath(path, paint)
    for ((index, point) in vertices.withIndex()) {
        paint.style = if (index == 0) Paint.Style.STROKE else Paint.Style.FILL
        canvas.drawCircle((point.x * width).toFloat(), (point.y * height).toFloat(), 4f * dp, paint)
    }
}
