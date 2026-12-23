package com.poise.android.rek
import org.junit.Assert.*
import org.junit.Test

class CompanionLayoutTest {
    @Test fun layoutVisibilityDoesNotEncodeCapturePermission() {
        assertTrue(CompanionLayoutMode.SPLIT.showProgram && CompanionLayoutMode.SPLIT.showCamera)
        assertTrue(CompanionLayoutMode.PROGRAM.showProgram)
        assertFalse(CompanionLayoutMode.PROGRAM.showCamera)
        assertFalse(CompanionLayoutMode.CAMERA.showProgram)
        assertTrue(CompanionLayoutMode.CAMERA.showCamera)
        assertFalse(CompanionLayoutMode.CONTROLS.showCamera || CompanionLayoutMode.CONTROLS.showProgram)
    }
    @Test fun storedPreferencesAreValidated() {
        val fallback = CompanionLayoutConfig.fromStored("unknown",999,false,true)
        assertEquals(CompanionLayoutMode.SPLIT,fallback.mode)
        assertEquals(320,fallback.heightDp)
        assertEquals(120,CompanionLayoutConfig.fromStored(null,0,false,true).heightDp)
        assertEquals(CompanionLayoutMode.CAMERA,CompanionLayoutConfig.fromStored("CAMERA",200,true,false).mode)
    }
}
