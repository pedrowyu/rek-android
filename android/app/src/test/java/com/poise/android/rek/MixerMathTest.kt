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
    @Test fun smootherAttacksInstantly() {
        val smoother = MeterSmoother()
        assertEquals(-30f, smoother.update(-30f, 0)!!, 0.001f)
        assertEquals(-6f, smoother.update(-6f, 50)!!, 0.001f) // no attack lag
        assertEquals(-3f, smoother.update(-3f, 50)!!, 0.001f) // even within the same frame time
    }
    @Test fun smootherDecaysAtConfiguredRate() {
        val smoother = MeterSmoother(decayDbPerSec = 30f)
        smoother.update(-6f, 0)
        assertEquals(-7.5f, smoother.update(-40f, 50)!!, 0.001f) // one 50 ms sample step
        assertEquals(-21f, smoother.update(-40f, 500)!!, 0.001f)
        assertEquals(-36f, smoother.update(-40f, 1000)!!, 0.001f)
    }
    @Test fun smootherNeverOvershootsBelowTarget() {
        val smoother = MeterSmoother(decayDbPerSec = 30f)
        smoother.update(-6f, 0)
        assertEquals(-40f, smoother.update(-40f, 5000)!!, 0.001f) // long gap lands on target
        assertEquals(-40f, smoother.update(-40f, 6000)!!, 0.001f) // and stays there
        assertEquals(-40f, smoother.update(-40f, 6000)!!, 0.001f) // zero dt does not move it
    }
    @Test fun smootherDecaysToNullOnMuteOrSilence() {
        val smoother = MeterSmoother(decayDbPerSec = 30f)
        assertNull(smoother.update(null, 0))
        smoother.update(-6f, 0)
        assertEquals(-36f, smoother.update(null, 1000)!!, 0.001f) // falls, does not snap off
        assertNull(smoother.update(null, 2000)) // reached the -60 dB floor
        assertNull(smoother.update(-80f, 3000)) // below-floor sample reads as silence
        assertEquals(-20f, smoother.update(-20f, 3050)!!, 0.001f) // attacks again from null
    }
    @Test fun smootherIgnoresBackwardsClock() {
        val smoother = MeterSmoother(decayDbPerSec = 30f)
        smoother.update(-6f, 1000)
        assertEquals(-6f, smoother.update(-40f, 500)!!, 0.001f) // no negative decay
        assertEquals(-21f, smoother.update(-40f, 1500)!!, 0.001f) // dt measured from 1000
    }
    @Test fun smootherResetClearsLevel() {
        val smoother = MeterSmoother()
        smoother.update(-6f, 0)
        smoother.reset()
        assertNull(smoother.db)
        assertNull(smoother.update(null, 50))
    }

    @Test fun muteTrackerRecordsStretches() {
        val tracker = MuteTracker()
        tracker.set(true, 2_000_000)
        tracker.set(true, 3_000_000) // repeated mute does not restart the stretch
        tracker.set(false, 5_000_000)
        tracker.set(true, 8_000_000)
        assertEquals(listOf(MuteInterval(2_000_000, 5_000_000), MuteInterval(8_000_000, 10_000_000)),
            tracker.finish(10_000_000)) // still muted at the end closes at recording end
    }
    @Test fun muteTrackerIgnoresEmptyStretch() {
        val tracker = MuteTracker()
        tracker.set(true, 1_000_000)
        tracker.set(false, 1_000_000)
        assertTrue(tracker.finish(2_000_000).isEmpty())
    }
    @Test fun muteGainSilencesOnlyInsideStretch() {
        val mutes = listOf(MuteInterval(2_000_000, 5_000_000))
        assertEquals(0.65f, MuteAutomation.gain(0.65f, mutes, 1_999_999), 0.001f)
        assertEquals(0f, MuteAutomation.gain(0.65f, mutes, 2_000_000), 0.001f)
        assertEquals(0f, MuteAutomation.gain(0.65f, mutes, 4_999_999), 0.001f)
        assertEquals(0.65f, MuteAutomation.gain(0.65f, mutes, 5_000_000), 0.001f) // unmute restores slider
    }
    @Test fun muteEncodeDecodeRoundTrip() {
        val mutes = listOf(MuteInterval(0, 1_500_000), MuteInterval(3_000_000, 4_000_000))
        assertEquals(mutes, MuteAutomation.decode(MuteAutomation.encode(mutes)))
        assertTrue(MuteAutomation.decode(null).isEmpty())
        assertTrue(MuteAutomation.decode("").isEmpty())
        assertTrue(MuteAutomation.decode("lixo").isEmpty())
    }
    @Test fun muteNormalizeMergesOverlaps() {
        assertEquals(listOf(MuteInterval(0, 3_000_000)),
            MuteAutomation.normalize(listOf(MuteInterval(2_000_000, 3_000_000), MuteInterval(0, 2_500_000))))
    }
    @Test fun muteGateAnswersBySamplePosition() {
        val gate = MuteGate(listOf(MuteInterval(1_000_000, 2_000_000)), 48000)
        assertFalse(gate.mutedAt(47_999))
        assertTrue(gate.mutedAt(48_000))
        assertTrue(gate.mutedAt(95_999))
        assertFalse(gate.mutedAt(96_000))
        assertFalse(gate.mutedAt(1_000_000))
    }

    @Test fun panelSideFollowsCentre() {
        assertFalse(PanelPlacement.sideRight(100, 1080))
        assertTrue(PanelPlacement.sideRight(900, 1080))
        assertTrue(PanelPlacement.sideRight(540, 1080)) // exact centre docks right
    }
    @Test fun panelDocksToChosenEdge() {
        assertEquals(4, PanelPlacement.xForSide(false, 1080, 200, 4))
        assertEquals(876, PanelPlacement.xForSide(true, 1080, 200, 4))
        assertEquals(0, PanelPlacement.xForSide(true, 300, 400, 4)) // wider than screen: clamp
    }
    @Test fun panelYClampsInPortraitAndLandscape() {
        assertEquals(4, PanelPlacement.clampY(-50, 2400, 900, 4))
        assertEquals(1496, PanelPlacement.clampY(5000, 2400, 900, 4))
        assertEquals(196, PanelPlacement.clampY(5000, 1080, 880, 4)) // landscape height
        assertEquals(4, PanelPlacement.clampY(100, 800, 900, 4)) // taller than screen: top margin
    }
    @Test fun mixerCardSitsOnInnerSide() {
        assertTrue(PanelPlacement.mixerBeforeStrip(true)) // docked right: card left of strip
        assertFalse(PanelPlacement.mixerBeforeStrip(false)) // docked left: card right of strip
    }
    @Test fun reorderOnlyWhenSideActuallyChanges() {
        // Dragging right -> left with the mixer open must reorder exactly once.
        assertTrue(PanelPlacement.needsReorder(false, mixerPresent = true, mixerFirst = true))
        assertTrue(PanelPlacement.needsReorder(true, mixerPresent = true, mixerFirst = false))
        // Already on the inner side: no detach/re-add (the left-drag crash path).
        assertFalse(PanelPlacement.needsReorder(true, mixerPresent = true, mixerFirst = true))
        assertFalse(PanelPlacement.needsReorder(false, mixerPresent = true, mixerFirst = false))
        // No mixer card: strip alone never needs reordering.
        assertFalse(PanelPlacement.needsReorder(false, mixerPresent = false, mixerFirst = false))
        assertFalse(PanelPlacement.needsReorder(true, mixerPresent = false, mixerFirst = true))
    }
}
