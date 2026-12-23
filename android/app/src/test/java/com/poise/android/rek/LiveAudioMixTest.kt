package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class LiveAudioMixTest {
    private fun pcm(vararg samples: Int) = samples.flatMap { listOf(it.toByte(), (it shr 8).toByte()) }.toByteArray()
    @Test fun voiceAndGameHaveIndependentGains() {
        val data = pcm(8192, -8192, 8192, -8192)
        val levels = LiveAudioMix.mix(data, floatArrayOf(.25f, .25f), 1f, false, 1f, false, 1f, false)
        assertArrayEquals(pcm(16384, 0, 16384, 0), data)
        assertNotNull(levels.voice)
        assertNotNull(levels.game)
        assertFalse(levels.clipped)
        val voiceOnly = pcm(8192, -8192)
        LiveAudioMix.mix(voiceOnly, floatArrayOf(.25f), 1f, false, 1f, true, 1f, false)
        assertArrayEquals(pcm(8192, 8192), voiceOnly)
    }
    @Test fun masterMuteAndClipping() {
        val data = pcm(32767, 32767)
        assertTrue(LiveAudioMix.mix(data, floatArrayOf(.5f), 1f, false, 1f, false, 1f, false).clipped)
        assertArrayEquals(pcm(32767, 32767), data)
        val muted = pcm(32767, 32767)
        assertNull(LiveAudioMix.mix(muted, floatArrayOf(.5f), 1f, false, 1f, false, 1f, true).master)
        assertArrayEquals(pcm(0, 0), muted)
    }
    @Test fun ringDropsOldAndPadsMissing() {
        val ring = LiveVoiceRing(3)
        ring.offer(floatArrayOf(1f, 2f, 3f, 4f))
        assertArrayEquals(floatArrayOf(2f, 3f, 4f, 0f), ring.take(4), .001f)
    }
    @Test fun monoRespectsMute() {
        val data = pcm(3000, -3000)
        LiveAudioMix.mono(data, floatArrayOf(.5f, -.5f), 1f, true, 1f, false)
        assertArrayEquals(pcm(0, 0), data)
    }
}
