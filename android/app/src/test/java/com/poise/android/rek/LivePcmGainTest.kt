package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class LivePcmGainTest {
    private fun pcm(vararg samples: Int): ByteArray = samples.flatMap { listOf(it.toByte(), (it shr 8).toByte()) }.toByteArray()

    @Test fun gainAndClipping() {
        val data = pcm(10000, -10000, 30000, -30000)
        val peak = LivePcmGain.process(data, 1.5f, false)
        assertArrayEquals(pcm(15000, -15000, 32767, -32768), data)
        assertEquals(0f, peak!!, .01f)
    }

    @Test fun muteProducesSilence() {
        val data = pcm(1000, -1000)
        assertNull(LivePcmGain.process(data, 1f, true))
        assertArrayEquals(pcm(0, 0), data)
    }

    @Test fun platformStartingProfilesStayWithinBounds() {
        LiveProfile.values().forEach { profile ->
            listOf(480, 720, 1080).forEach { assertTrue(profile.bitrateFor(it) in 2..profile.maxBitrate) }
        }
        assertEquals(3, LiveProfile.TWITCH.bitrateFor(720))
        assertEquals(8, LiveProfile.YOUTUBE.bitrateFor(720))
    }
}
