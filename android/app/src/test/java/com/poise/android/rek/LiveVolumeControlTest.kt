package com.poise.android.rek

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveVolumeControlTest {
    @Test fun referenceAndMuteMatchRecording() {
        val f = LiveVolumeFollower()
        assertEquals(1f, f.sample(8, 15, false), .001f)
        assertEquals(.5f, f.sample(4, 15, false), .001f)
        assertEquals(1f, f.sample(15, 15, false), .001f)
        assertEquals(0f, f.sample(0, 15, false), .001f)
        assertEquals(0f, f.sample(8, 15, true), .001f)
        assertEquals(1f, f.sample(8, 15, false), .001f)
    }
    @Test fun zeroReferenceAndRearm() {
        val f = LiveVolumeFollower()
        assertEquals(0f, f.sample(0, 10, false), .001f)
        assertEquals(.5f, f.sample(5, 10, false), .001f)
        f.reset()
        assertEquals(1f, f.sample(5, 10, false), .001f)
        assertEquals(.4f, f.sample(2, 10, false), .001f)
    }
    @Test fun independentStreamsAndMixerMultiplication() {
        val game = LiveVolumeFollower()
        val call = LiveVolumeFollower()
        game.sample(10, 15, false)
        call.sample(4, 5, false)
        assertEquals(.4f, LiveVolumeControl.effectiveGain(.8f,game.sample(5,15,false)), .001f)
        assertEquals(.65f, LiveVolumeControl.effectiveGain(.65f,call.sample(4,5,false)), .001f)
        assertEquals(0f, LiveVolumeControl.effectiveGain(.65f,call.sample(0,5,false)), .001f)
        assertEquals("MIX", LiveVolumeControl.mode("unknown"))
    }
}
