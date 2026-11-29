package com.greenezone.gzphotoeditor.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView

/** The request belongs to the active Regular canvas and is released when it goes away. */
@Composable
internal fun useRegularWidePreviewWindow(requested: Boolean): Boolean {
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    val window = remember(view) { regularPreviewWindow(view.context) }
    val supported = requested && configuration.isScreenWideColorGamut && view.isHardwareAccelerated &&
        view.display?.isWideColorGamut == true
    val active = remember(window, supported) { mutableStateOf(false) }
    DisposableEffect(window, supported) {
        if (supported && window != null) {
            val previous = window.colorMode
            val wide = ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
            window.colorMode = wide
            active.value = window.isWideColorGamut
            onDispose {
                if (window.colorMode == wide) window.colorMode = previous
            }
        } else {
            onDispose { }
        }
    }
    return active.value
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
