package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import com.greenezone.gzphotoeditor.ui.WorkspaceOperationToken
import com.greenezone.gzphotoeditor.ui.applicationGifPreviewPreparation

internal data class GifStockPickerDiagnosticTarget(
    val observer: GifStockPickerObservation,
    val activityBinding: String
)

/** A per-Activity diagnostic lookup. It never supplies a picker, registry or owner. */
internal val LocalGifStockPickerDiagnostics =
    staticCompositionLocalOf<((Activity?) -> GifStockPickerDiagnosticTarget?)?> { null }

class MainActivity : ComponentActivity() {
    internal var gifStockPickerObservation: GifStockPickerObservation? = null

    private val gifStockPickerDiagnostics: (Activity?) -> GifStockPickerDiagnosticTarget? = { activity ->
        gifStockPickerObservation?.let { observer ->
            val binding = when {
                activity == null -> "missing"
                activity === this -> "same-activity"
                activity is MainActivity -> "different-main-activity"
                else -> "different-activity"
            }
            GifStockPickerDiagnosticTarget(observer, binding)
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        val observation = gifStockPickerObservation
        if (observation == null) {
            super.startActivityForResult(intent, requestCode, options)
        } else {
            observation.platformEntered(requestCode)
            try {
                super.startActivityForResult(intent, requestCode, options)
            } catch (failure: Throwable) {
                observation.platformThrew(failure)
                throw failure
            }
            observation.platformReturned()
        }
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
            )) {
                CompositionLocalProvider(LocalGifStockPickerDiagnostics provides gifStockPickerDiagnostics) {
                    PhotoEditorScreen(recoverStandaloneRegular = true)
                }
            }
        }
    }

    override fun onDestroy() {
        gifStockPickerObservation?.retireActivity()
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

    private data class LaunchTrace(
        val lastStage: String = "armed",
        val activityRetired: Boolean = false,
        val departure: String = "unobserved",
        val submission: String = "unobserved",
        val activity: String = "unobserved",
        val scopedToken: String = "unobserved",
        val tokenAdmission: String = "unobserved",
        val platform: String = "unobserved",
        val platformRequestCode: Int? = null,
        val launcher: String = "unobserved"
    )

    @Volatile private var trace = LaunchTrace()
    private var observedDeparture: WorkspaceOperationToken? = null
    private var submitting: WorkspaceOperationToken? = null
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

    private fun describeToken(token: WorkspaceOperationToken): String =
        "ownerMatches=" + (token.ownerId == ownerId) + ",revision=" + token.contentRevision

    fun observeDeparture(previous: WorkspaceOperationToken?, current: WorkspaceOperationToken?, enabled: Boolean) {
        val accepted = current?.takeUnless { it === previous }
        observedDeparture = accepted
        trace = trace.copy(
            lastStage = if (accepted == null) "no-departure-request" else "departure-captured",
            departure = accepted?.let(::describeToken) ?: "enabled=" + enabled + ",priorPending=" + (previous != null)
        )
    }

    fun observeSubmission(token: WorkspaceOperationToken) {
        trace = trace.copy(
            lastStage = "picker-request-submitted",
            submission = describeToken(token) + ",sameOperation=" +
                observedDeparture?.let { it.operationId == token.operationId }
        )
    }

    fun observeLauncher(token: WorkspaceOperationToken, binding: String, sameObserver: Boolean, start: () -> Unit) {
        val previous = submitting
        submitting = token
        trace = trace.copy(lastStage = "launcher-entered",
            activity = binding + ",sameArmedObserver=" + sameObserver, scopedToken = describeToken(token),
            launcher = "entered")
        try {
            start()
            trace = trace.copy(lastStage = "launcher-returned", launcher = "returned")
        } finally {
            submitting = previous
        }
    }

    fun platformEntered(requestCode: Int) {
        if (submitting == null) return
        trace = trace.copy(lastStage = "platform-entered", platform = "entered", platformRequestCode = requestCode)
    }

    fun platformReturned() {
        if (submitting == null) return
        trace = trace.copy(lastStage = "platform-returned", platform = "returned")
    }

    fun platformThrew(failure: Throwable) {
        if (submitting == null) return
        trace = trace.copy(lastStage = "platform-threw", platform = "threw " + failure.javaClass.simpleName)
    }

    fun launcherCaught(failure: Exception) {
        trace = trace.copy(lastStage = "launcher-caught", launcher = "caught " + failure.javaClass.simpleName)
    }

    fun retireActivity() {
        trace = trace.copy(activityRetired = true)
    }

    fun launchDiagnostics(): String = "expectedRevision=" + revision + ", " + trace

    fun launch(token: WorkspaceOperationToken, start: () -> Unit) {
        val previous = launching
        launching = token.takeIf { it.ownerId == ownerId && it.contentRevision == revision }
        trace = trace.copy(lastStage = "token-checked",
            tokenAdmission = (if (launching == null) "refused " else "admitted ") + describeToken(token))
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
