package com.greenezone.gzphotoeditor.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

/** Opt-in diagnostics for the mounted position action's first physical tap. */
internal object ProEffectMaskPositionProbe {
    @Volatile var observer: ((String) -> Unit)? = null

    fun record(event: () -> String) {
        observer?.invoke(event())
    }
}

private val positionProbePasses = listOf(PointerEventPass.Initial, PointerEventPass.Final)

internal fun Modifier.probeEffectMaskPositionPointer(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            for (pass in positionProbePasses) {
                val event = awaitPointerEvent(pass)
                for (change in event.changes) {
                    if (change.pressed != change.previousPressed) {
                        ProEffectMaskPositionProbe.record {
                            "button-pointer pass=$pass pressed=${change.pressed} time=${change.uptimeMillis} " +
                                "position=${change.position} consumed=${change.isConsumed}"
                        }
                    }
                }
            }
        }
    }
}
