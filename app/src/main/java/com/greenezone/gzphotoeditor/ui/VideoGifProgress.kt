package com.greenezone.gzphotoeditor.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.roundToInt

/** Keeps the video progress status available before the editor's next composition. */
internal class VideoGifProgressView(context: Context) : LinearLayout(context) {
    private val status = TextView(context)
    private val cancel = Button(context)
    private var firstLayout: (() -> Unit)? = null
    private var firstDraw: (() -> Unit)? = null

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val inset = (14 * resources.displayMetrics.density).roundToInt()
        setPadding(inset, inset, inset, inset)
        setBackgroundColor(Color.rgb(28, 36, 43))
        isClickable = true
        visibility = View.INVISIBLE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(ProgressBar(context), LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        status.setTextColor(Color.WHITE)
        status.gravity = Gravity.CENTER
        status.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        addView(status, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        cancel.text = "Cancel export"
        addView(cancel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    fun bind(onCancel: () -> Unit, onLayout: () -> Unit, onDraw: () -> Unit) {
        cancel.setOnClickListener { onCancel() }
        firstLayout = onLayout
        firstDraw = onDraw
    }

    fun render(show: Boolean, message: String, canCancel: Boolean) {
        status.text = message.ifBlank { "Preparing GIF…" }
        cancel.isEnabled = canCancel
        importantForAccessibility = if (show) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        visibility = if (show) View.VISIBLE else View.INVISIBLE
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (visibility == View.VISIBLE) firstLayout?.invoke()
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (visibility == View.VISIBLE && isLaidOut) firstLayout?.invoke()
        super.dispatchDraw(canvas)
        if (visibility == View.VISIBLE) firstDraw?.invoke()
    }
}

@Composable
internal fun VideoGifProgress(operation: GifExportOperation, modifier: Modifier = Modifier) {
    AndroidView(
        factory = { context -> VideoGifProgressView(context).also(operation::attachEarlyProgress) },
        update = { it.render(operation.active, operation.progress, operation.canCancel) },
        onRelease = operation::detachEarlyProgress,
        modifier = modifier
    )
}
