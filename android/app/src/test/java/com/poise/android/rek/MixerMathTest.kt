package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class MixerMathTest {
    @Test fun fractionMapsFloorAndCeiling() {
        assertEquals(0f, MixerMath.fraction(null), 0.001f)
        assertEquals(0f, MixerMath.fraction(-60f), 0.001f)
        assertEquals(0.5f, MixerMath.fraction(-30f), 0.001f)
        assertEquals(1f, MixerMath.fraction(0f), 0.001f)
        assertEquals(1f, MixerMath.fraction(3f), 0.001f)
    }
    @Test fun zonesTurnYellowThenRed() {
        assertEquals(0, MixerMath.zone(-20f))
        assertEquals(1, MixerMath.zone(-12f))
        assertEquals(1, MixerMath.zone(-6f))
        assertEquals(2, MixerMath.zone(-3f))
        assertEquals(2, MixerMath.zone(0f))
        assertEquals(0, MixerMath.zone(null))
    }
    @Test fun clippingAtMinusOneDb() {
        assertFalse(MixerMath.isClipping(-1.1f))
        assertTrue(MixerMath.isClipping(-1f))
        assertTrue(MixerMath.isClipping(0f))
        assertFalse(MixerMath.isClipping(null))
    }
    @Test fun muteWinsOverSlider() {
        assertEquals(0f, MixerMath.effective(1.5f, true), 0.001f)
        assertEquals(1.5f, MixerMath.effective(2f, false), 0.001f)
        assertEquals(0.65f, MixerMath.effective(0.65f, false), 0.001f)
    }
    @Test fun postFaderAppliesSliderAndMute() {
        assertEquals(-20f, MixerMath.postFader(-20f, 1f, false)!!, 0.01f)
        assertEquals(-26.02f, MixerMath.postFader(-20f, 0.5f, false)!!, 0.01f)
        assertNull(MixerMath.postFader(-20f, 1f, true))
        assertNull(MixerMath.postFader(-20f, 0f, false))
        assertNull(MixerMath.postFader(null, 1f, false))
    }
    @Test fun stepClampsToSliderRange() {
        assertEquals(0f, MixerMath.step(0.05f, -0.1f), 0.001f)
        assertEquals(1.5f, MixerMath.step(1.45f, 0.1f), 0.001f)
    }
    @Test fun peakHoldsThenFalls() {
        val hold = PeakHold(holdMs = 2000, fallDbPerSec = 12f)
        assertEquals(-6f, hold.update(-6f, 0)!!, 0.001f)
        assertEquals(-6f, hold.update(-30f, 1000)!!, 0.001f) // still holding
        assertEquals(-18f, hold.update(-30f, 3000)!!, 0.001f) // 1 s of fall after hold
        assertEquals(-3f, hold.update(-3f, 3100)!!, 0.001f) // new peak wins
    }
    @Test fun clipLatchesForThreeSeconds() {
        val hold = PeakHold()
        hold.update(-0.5f, 0)
        assertTrue(hold.clipping(1000))
        hold.update(-40f, 2000)
        assertTrue(hold.clipping(2999))
        assertFalse(hold.clipping(3000))
    }
    @Test fun peakClearsBelowFloor() {
        val hold = PeakHold(holdMs = 0, fallDbPerSec = 60f)
        hold.update(-30f, 0)
        assertNull(hold.update(null, 1000))
    }
}
