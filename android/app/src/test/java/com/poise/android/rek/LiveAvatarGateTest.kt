package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class LiveAvatarGateTest {
    @Test fun gateUsesThresholdHysteresisAndHold() {
        val gate = LiveAvatarGate()
        assertFalse(gate.update(-50f,1000,-38f,220))
        assertTrue(gate.update(-30f,1100,-38f,220))
        assertTrue(gate.update(-40f,1200,-38f,220))
        assertTrue(gate.update(-50f,1300,-38f,220))
        assertFalse(gate.update(-50f,1420,-38f,220))
        assertFalse(gate.update(-40f,1500,-38f,220))
    }
    @Test fun missingOrMutedVoiceClosesImmediately() {
        val gate = LiveAvatarGate()
        assertTrue(gate.update(-20f,1000,-38f,600))
        assertFalse(gate.update(null,1010,-38f,600))
        assertFalse(gate.update(Float.NaN,1020,-38f,600))
    }
    @Test fun settingsAreBounded() {
        val config = LiveAvatarConfig(thresholdDb = Float.NaN, holdMs = 9999,
            placement = LiveLayerPlacement(keyGreen = true)).sanitized()
        assertEquals(-38f, config.thresholdDb,0f)
        assertEquals(600,config.holdMs)
        assertFalse(config.placement.keyGreen)
    }
}
