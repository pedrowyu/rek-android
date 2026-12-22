package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class MediaVolumeGateTest {
    @Test fun gainAutomationZeroSilencesAndRestores() {
        val pts = listOf(GainPoint(0, 1f), GainPoint(2_000_000, 0f), GainPoint(5_000_000, 0.5f))
        assertEquals(1f, GainAutomation.gainAt(pts, 1_000_000), 0.001f)
        assertEquals(0f, GainAutomation.gainAt(pts, 2_080_000), 0.001f) // after 80 ms ramp
        assertEquals(0.5f, GainAutomation.gainAt(pts, 6_000_000), 0.001f)
        assertEquals(pts, GainAutomation.decode(GainAutomation.encode(pts)))
        assertTrue(GainAutomation.decode("lixo").isEmpty())
        assertEquals(1f, GainAutomation.gainAt(emptyList(), 123), 0.001f)
    }
    @Test fun gainGateRampsBySample() {
        val gate = GainGate(listOf(GainPoint(0, 1f), GainPoint(1_000_000, 0f)), 48000)
        assertEquals(1f, gate.gainAt(47_999), 0.001f)
        assertEquals(0.5f, gate.gainAt(48_000 + 1920), 0.01f) // halfway through 80 ms ramp
        assertEquals(0f, gate.gainAt(48_000 + 3840), 0.001f)
    }
    @Test fun gainTrackerDedupes() {
        val t = GainTracker(); t.set(1f, 0); t.set(1f, 1000); t.set(0f, 2000); t.set(0f, 3000)
        assertEquals(listOf(GainPoint(0, 1f), GainPoint(2000, 0f)), t.finish())
    }
    private fun frame(db: Float, n: Int = 512): FloatArray =
        FloatArray(n) { AudioMath.linear(db) }
    @Test fun silenceGateHoldsThenClosesAndReopens() {
        val gate = SilenceGate(48000)
        gate.update(frame(-35f)); assertTrue(gate.open); assertTrue(gate.speech)
        // 300 ms of quiet: still open (hang 350 ms)
        repeat(28) { gate.update(frame(-70f)) }; assertTrue(gate.open)
        repeat(10) { gate.update(frame(-70f)) }; assertFalse(gate.open); assertFalse(gate.speech)
        gate.update(frame(-53f)); assertFalse(gate.open) // hysteresis: -53 does not reopen
        gate.update(frame(-49f)); assertTrue(gate.open)
    }
    @Test fun agcFreezesAndGateAttenuatesResidual() {
        val gain = MicGain(12f, true, 48000)
        val gate = SilenceGate(48000)
        // Speech at -35 dBFS: AGC adapts upward
        repeat(50) { gain.process(frame(-35f), gate.update(frame(-35f))) }
        val agcAfterSpeech = gain.currentAgcDb
        assertTrue(agcAfterSpeech > 1f)
        // Residual noise at -55 denoised, raw quiet: AGC must not keep rising, gate closes
        var out = FloatArray(0)
        repeat(200) { out = gain.process(frame(-55f), gate.update(frame(-70f))) }
        assertEquals(agcAfterSpeech, gain.currentAgcDb, 0.001f)
        assertTrue(gain.currentGateGain < 0.2f)
        // Residual out is far below where ungated AGC would have lifted it
        assertTrue(AudioMath.db(AudioMath.rms(out)) < -55f)
    }
    @Test fun mossSilentWindowThresholds() {
        assertTrue(MossFormerCleaner.isSilentWindow(FloatArray(192000) { 0.0005f }))
        assertFalse(MossFormerCleaner.isSilentWindow(FloatArray(192000) { if (it % 2 == 0) 0.01f else -0.01f }))
        val withWord = FloatArray(192000) { 0.0005f }; withWord[1000] = 0.05f
        assertFalse(MossFormerCleaner.isSilentWindow(withWord)) // a peak means possible speech
    }
}
