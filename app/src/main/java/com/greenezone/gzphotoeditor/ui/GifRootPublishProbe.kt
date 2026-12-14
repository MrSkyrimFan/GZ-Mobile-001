package com.greenezone.gzphotoeditor.ui

import java.io.File

/** Default-inert observation of the GIF checkpoint's verified, not-yet-committed payload. */
internal object GifRootPublishProbe {
    /** Called before the shared writer removes its pending marker; observers must not read the locked store. */
    @Volatile
    var onVerifiedCandidate: ((File) -> Unit)? = null
}
