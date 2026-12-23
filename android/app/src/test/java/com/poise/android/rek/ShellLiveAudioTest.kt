package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class ShellLiveAudioTest {
    @Test fun layoutRequiresRealSources() {
        val base = "ok=1;micStartNs=10;callStartNs=20;voiceComm=true"
        assertEquals(ShellLiveLayout(true, true, true), ShellLiveLayout.parse(base + ";split=1;gameStartNs=30", true, true))
        assertEquals(ShellLiveLayout(true, true, false), ShellLiveLayout.parse(base + ";split=0;gameStartNs=0", true, true))
        assertEquals(ShellLiveLayout(true, true, false), ShellLiveLayout.parse(base + ";split=1;gameStartNs=0", true, true))
        assertNull(ShellLiveLayout.parse(base.replace("voiceComm=true", "voiceComm=false"), true, true))
        assertNull(ShellLiveLayout.parse(base.replace("micStartNs=10", "micStartNs=0"), true, true))
    }

    @Test fun callHasIndependentVolumeAndMute() {
        val out = ByteArray(4)
        val result = ShellLiveMix.mix(out, floatArrayOf(.25f), floatArrayOf(.25f), floatArrayOf(.25f),
            1f, false, 1f, false, 1f, true, 1f, false)
        assertEquals(.5f, LiveAudioMix.pcmAt(out, 0), .0001f)
        assertEquals(.5f, LiveAudioMix.pcmAt(out, 2), .0001f)
        assertNull(result.call)
        val callOnly = ShellLiveMix.mix(out, floatArrayOf(.25f), floatArrayOf(.25f), floatArrayOf(.25f),
            1f, true, 1f, true, .5f, false, 1f, false)
        assertEquals(.125f, LiveAudioMix.pcmAt(out, 0), .0001f)
        assertNotNull(callOnly.call)
        assertNull(callOnly.voice)
        assertNull(callOnly.game)
    }
}
