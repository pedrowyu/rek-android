package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class CompanionLiveRolesTest {
    @Test fun distinctPeersAreIsolated() {
        val roles = CompanionLiveRoles("camera","monitor")
        assertEquals(setOf("camera","monitor"),roles.ids)
        assertTrue(roles.cameraAllowed("camera"))
        assertFalse(roles.cameraAllowed("monitor"))
        assertTrue(roles.programAllowed("monitor"))
        assertFalse(roles.programAllowed("camera"))
        assertFalse(roles.cameraAllowed("unknown"))
        assertFalse(roles.programAllowed("unknown"))
    }
    @Test fun combinedAndOptionalRoles() {
        val both = CompanionLiveRoles("both","both")
        assertEquals(setOf("both"),both.ids)
        assertTrue(both.cameraAllowed("both") && both.programAllowed("both"))
        assertFalse(CompanionLiveRoles(null,"monitor").cameraAllowed("monitor"))
        assertFalse(CompanionLiveRoles("camera",null).programAllowed("camera"))
        assertTrue(CompanionLiveRoles(null,null).ids.isEmpty())
    }
}
