package com.greenezone.gzphotoeditor.ui

/** Opt-in scoped instrumentation. The ordinary app leaves the observer absent. */
internal object ProEffectMaskPositionProbe {
    @Volatile var observer: ((String) -> Unit)? = null

    fun record(event: () -> String) {
        observer?.invoke(event())
    }
}
