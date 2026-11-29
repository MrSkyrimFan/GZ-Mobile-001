package com.greenezone.gzphotoeditor.editor

/** A provisional persistent read grant can be shared by concurrent link requests. */
internal class ProLinkGrantLeases {
    private class Grant(val release: () -> Unit) {
        var holders = 1
        var adopted = false
    }

    internal class Lease(
        private val retainGrant: () -> Unit,
        private val releaseGrant: () -> Unit
    ) {
        fun adopted() = retainGrant()
        fun close() = releaseGrant()
    }

    private val lock = Any()
    private val grants = mutableMapOf<String, Grant>()

    fun hold(key: String, alreadyHeld: () -> Boolean, acquire: () -> Unit, release: () -> Unit): Lease? =
        synchronized(lock) {
            val current = grants[key]
            val grant = if (current == null) {
                if (alreadyHeld()) return@synchronized null
                acquire()
                Grant(release).also { grants[key] = it }
            } else {
                current.holders++
                current
            }
            var closed = false
            Lease(retainGrant = {
                synchronized(lock) {
                    if (!closed) grant.adopted = true
                }
            }, releaseGrant = {
                synchronized(lock) {
                    if (!closed) {
                        closed = true
                        grant.holders--
                        if (grant.holders == 0) {
                            grants.remove(key)
                            if (!grant.adopted) grant.release()
                        }
                    }
                }
            })
        }
}
