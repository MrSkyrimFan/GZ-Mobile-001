package com.greenezone.gzphotoeditor.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import com.greenezone.gzphotoeditor.editor.supportsRegularHdrPreview

internal enum class RegularPreviewColor { SDR, DISPLAY_P3, HDR }

@Composable
internal fun regularHdrPreviewAvailable(): Boolean {
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    val supported = remember(view, configuration) { mutableStateOf(false) }
    DisposableEffect(view, configuration) {
        fun refresh() {
            supported.value = supportsRegularHdrPreview(Build.VERSION.SDK_INT, view.isHardwareAccelerated,
                view.display?.isHdr == true)
        }
        refresh()
        val manager = if (Build.VERSION.SDK_INT >= 34) view.context.getSystemService(DisplayManager::class.java) else null
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = refresh()
            override fun onDisplayChanged(displayId: Int) = refresh()
            override fun onDisplayRemoved(displayId: Int) = refresh()
        }
        manager?.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        onDispose { manager?.unregisterDisplayListener(listener) }
    }
    return supported.value
}

/** The active Regular canvas owns one display color mode and restores the previous mode on exit. */
@Composable
internal fun useRegularPreviewColorWindow(
    wideRequested: Boolean, hdrRequested: Boolean, onHdrRefused: () -> Unit
): RegularPreviewColor {
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    val window = remember(view) { regularPreviewWindow(view.context) }
    val wideSupported = wideRequested && configuration.isScreenWideColorGamut && view.isHardwareAccelerated &&
        view.display?.isWideColorGamut == true
    val color = when {
        hdrRequested -> RegularPreviewColor.HDR
        wideSupported -> RegularPreviewColor.DISPLAY_P3
        else -> RegularPreviewColor.SDR
    }
    // Null is the initial composition, before the window has answered the request.
    val active = remember(window, color) { mutableStateOf<RegularPreviewColor?>(null) }
    DisposableEffect(window, color) {
        if (window != null && color != RegularPreviewColor.SDR) {
            val previous = window.colorMode
            val mode = if (color == RegularPreviewColor.HDR) ActivityInfo.COLOR_MODE_HDR
                else ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
            val accepted = try {
                window.colorMode = mode
                window.colorMode == mode
            } catch (_: IllegalArgumentException) {
                false
            } catch (_: UnsupportedOperationException) {
                false
            }
            active.value = if (accepted && (color != RegularPreviewColor.DISPLAY_P3 || window.isWideColorGamut))
                color else RegularPreviewColor.SDR
            onDispose {
                if (accepted && previous != mode && window.colorMode == mode) window.colorMode = previous
            }
        } else {
            active.value = RegularPreviewColor.SDR
            onDispose { }
        }
    }
    val acquired = active.value ?: return RegularPreviewColor.SDR
    if (hdrRequested && (acquired != RegularPreviewColor.HDR || window?.colorMode != ActivityInfo.COLOR_MODE_HDR)) {
        SideEffect { onHdrRefused() }
        return RegularPreviewColor.SDR
    }
    return acquired
}

private fun regularPreviewWindow(context: Context): Window? {
    var owner: Context? = context
    while (owner != null) {
        if (owner is Activity) return owner.window
        val parent = (owner as? ContextWrapper)?.baseContext
        if (parent === owner) break
        owner = parent
    }
    return null
}
