package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test

class ProLinkGrantLeasesTest {
    private class Permission(var held: Boolean = false) {
        var acquired = 0
        var released = 0

        fun hold(ledger: ProLinkGrantLeases, key: String) =
            ledger.hold(key, { held }, acquire = {
                assertFalse(held)
                acquired++
                held = true
            }, release = {
                assertTrue(held)
                released++
                held = false
            })
    }

    @Test fun staleCloseCannotReleaseTheSameGrantInstalledByANewerRequest() {
        val ledger = ProLinkGrantLeases()
        val permission = Permission()
        val first = requireNotNull(permission.hold(ledger, "picked"))
        val newer = requireNotNull(permission.hold(ledger, "picked"))
        assertEquals(1, permission.acquired)
        newer.adopted()
        first.close()
        newer.close()
        assertTrue(permission.held)
        assertEquals(0, permission.released)
        assertNull(permission.hold(ledger, "picked"))
    }

    @Test fun rejectedOverlappingRequestsReleaseOnlyTheLastProvisionalOwner() {
        val ledger = ProLinkGrantLeases()
        val permission = Permission()
        val external = Permission(held = true)
        assertNull(external.hold(ledger, "older"))
        val a = requireNotNull(permission.hold(ledger, "picked"))
        val b = requireNotNull(permission.hold(ledger, "picked"))
        a.close()
        a.close()
        assertTrue(permission.held)
        b.close()
        assertFalse(permission.held)
        assertEquals(1, permission.released)
        assertTrue(external.held)
        assertEquals(0, external.released)
    }
}
