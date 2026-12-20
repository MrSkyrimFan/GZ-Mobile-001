package com.greenezone.gzphotoeditor

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.WorkspaceOperationToken
import com.greenezone.gzphotoeditor.ui.applicationGifPreviewPreparation

class MainActivity : ComponentActivity() {
    internal var gifStockPickerObservation: GifStockPickerObservation? = null

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        super.startActivityForResult(intent, requestCode, options)
        gifStockPickerObservation?.started(intent, requestCode)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val observation = gifStockPickerObservation
        if (observation == null) {
            super.onActivityResult(requestCode, resultCode, data)
        } else {
            observation.receive(requestCode, resultCode, data) {
                super.onActivityResult(requestCode, resultCode, data)
            }
        }
    }


    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        applicationGifPreviewPreparation.resume(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF9BE7C4),
                onPrimary = Color(0xFF0E2821),
                secondary = Color(0xFFDFC59E),
                background = Color(0xFF0F1319),
                surface = Color(0xFF171D25),
                onSurface = Color(0xFFF2F5F5),
                surfaceVariant = Color(0xFF222A34),
                onSurfaceVariant = Color(0xFFCDD7DB)
            )) { PhotoEditorScreen(recoverStandaloneRegular = true) }
        }
    }

    override fun onDestroy() {
        gifStockPickerObservation = null
        super.onDestroy()
    }
}

/** Main-thread observation installed by one check on this Activity instance. */
internal class GifStockPickerObservation(private val ownerId: String, private val revision: Long) {
    data class Launch(
        val token: WorkspaceOperationToken,
        val requestCode: Int,
        val action: String?,
        val mimeType: String?,
        val component: ComponentName?
    )

    data class PlatformResult(
        val requestCode: Int,
        val resultCode: Int,
        val hasDataUri: Boolean,
        val hasClipUri: Boolean
    )

    data class Delivery(val token: WorkspaceOperationToken, val raw: PlatformResult, val uriCount: Int)

    private var launching: WorkspaceOperationToken? = null
    private var receiving: PlatformResult? = null
    private var registered: Delivery? = null

    @Volatile var launch: Launch? = null
        private set
    @Volatile var delivery: Delivery? = null
        private set
    @Volatile var launchCount = 0
        private set
    @Volatile var rawResultCount = 0
        private set
    @Volatile var registeredResultCount = 0
        private set

    fun launch(token: WorkspaceOperationToken, start: () -> Unit) {
        val previous = launching
        launching = token.takeIf { it.ownerId == ownerId && it.contentRevision == revision }
        try {
            start()
        } finally {
            launching = previous
        }
    }

    fun started(intent: Intent, requestCode: Int) {
        val token = launching ?: return
        launchCount++
        if (launchCount == 1) {
            launch = Launch(token, requestCode, intent.action, intent.type, intent.component)
        }
    }

    fun receive(requestCode: Int, resultCode: Int, data: Intent?, dispatch: () -> Unit) {
        if (launch?.requestCode != requestCode) {
            dispatch()
            return
        }
        rawResultCount++
        val previousRaw = receiving
        val previousRegistered = registered
        receiving = PlatformResult(requestCode, resultCode, data?.data != null,
            data?.clipData?.let { clip -> (0 until clip.itemCount).any { clip.getItemAt(it).uri != null } } == true)
        registered = null
        try {
            dispatch()
        } finally {
            receiving = previousRaw
            registered = previousRegistered
        }
    }

    fun registered(token: WorkspaceOperationToken, uriCount: Int) {
        registeredResultCount++
        val raw = receiving ?: return
        if (launch?.token == token && registeredResultCount == 1) {
            registered = Delivery(token, raw, uriCount)
        }
    }

    fun owned(token: WorkspaceOperationToken) {
        val match = registered ?: return
        if (match.token == token && delivery == null) delivery = match
    }
}
