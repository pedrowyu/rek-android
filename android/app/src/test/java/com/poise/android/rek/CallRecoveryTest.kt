package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.sin

class CallRecoveryTest {
    @Test fun limiterNeverExceedsCeilingAndHasNoFrameSteps() {
        val gain = MicGain(30f, false, 48000)
        var previous = 0f
        var maxJump = 0f
        for (f in 0 until 50) {
            val frame = FloatArray(480) { i -> (0.3 * sin(2 * Math.PI * 220 * (f * 480 + i) / 48000.0)).toFloat() }
            val out = gain.process(frame)
            out.forEach { assertTrue(abs(it) <= 0.95f + 1e-6f) }
            maxJump = maxOf(maxJump, abs(out[0] - previous))
            previous = out.last()
        }
        // A 220 Hz sine at 48 kHz moves < 0.03 FS per sample at full scale; frame-boundary
        // gain steps (Beta 04) produced jumps far above this.
        assertTrue("jump $maxJump", maxJump < 0.06f)
    }

    @Test fun limiterReleasesBackToMakeupGain() {
        val gain = MicGain(6.0206f, false, 48000)
        gain.process(FloatArray(480) { 0.9f }) // forces limiting
        var out = FloatArray(0)
        repeat(100) { out = gain.process(FloatArray(480) { 0.1f }) }
        assertEquals(0.2f, out.last(), 0.002f)
    }

    @Test fun alignerPadsOnlyRealGapsAndLeavesCushion() {
        val a = TimelineAligner(48000)
        a.advance(48000 * 10 - 4800) // 100 ms behind at 10 s: normal latency
        assertEquals(0L, a.pad(10_000))
        val b = TimelineAligner(48000)
        b.advance(48000 * 8) // 2 s gap (reconnect)
        val pad = b.pad(10_000)
        assertEquals(48000L * 2 - 4800, pad)
        b.advance(pad, true)
        assertEquals(pad, b.padded)
        assertEquals(0L, b.pad(10_000))
    }

    @Test fun safeSourcesNeverIncludePrivacySensitiveOnes() {
        // Auto-rotation chain (safe preference) never includes privacy-sensitive sources.
        val chain = MicSources.chain("MIC", true)
        assertFalse(chain.contains("VOICE_COMMUNICATION"))
        assertFalse(chain.contains("CAMCORDER"))
        assertEquals(listOf("MIC", "VOICE_RECOGNITION", "UNPROCESSED", "DEFAULT"), chain)
        assertEquals(listOf("VOICE_RECOGNITION", "MIC", "DEFAULT"), MicSources.chain("VOICE_RECOGNITION", false))
        // Explicit user A/B choice (beta14/2.0 dropdown) is honored first, whole recording.
        assertEquals("VOICE_COMMUNICATION", MicSources.chain("VOICE_COMMUNICATION", true).first())
        assertEquals("CAMCORDER", MicSources.chain("CAMCORDER", true).first())
    }

    @Test fun recoveryKeepsRotatingWithGrowingIntervalsWhileDeadInCall() {
        val r = MicRecovery(listOf("MIC", "VOICE_RECOGNITION", "UNPROCESSED"))
        assertNull(r.onSilenced(true, 0, inCall = true))
        assertEquals("VOICE_RECOGNITION", r.onSilenced(true, 3100, inCall = true))
        assertNull(r.onSilenced(true, 6200, inCall = true))
        assertEquals("UNPROCESSED", r.onSilenced(true, 9200, inCall = true))
        assertEquals("MIC", r.onSilenced(true, 21300, inCall = true))
        assertNull(r.onSilenced(false, 22000, inCall = true))
        assertNull(MicRecovery(listOf("MIC", "VOICE_RECOGNITION")).onSilenced(true, 10_000, inCall = false))
    }

    @Test fun callsSwitchToVoiceRecognitionChain() {
        assertEquals(listOf("VOICE_RECOGNITION", "DEFAULT", "MIC"), MicSources.callChain(false))
        assertEquals(listOf("DEFAULT", "VOICE_RECOGNITION", "MIC"), MicSources.callChain(false, "DEFAULT"))
        val r = MicRecovery(MicSources.chain("MIC", false), callChain = MicSources.callChain(false))
        assertEquals("MIC", r.source)
        assertTrue(r.setCall(true)); assertEquals("VOICE_RECOGNITION", r.source)
        assertFalse(r.setCall(true))
        assertTrue(r.setCall(false)); assertEquals("MIC", r.source)
    }

    @Test fun recoveryRetriesThenRotatesThenGivesUp() {
        val r = MicRecovery(listOf("MIC", "VOICE_RECOGNITION"), maxRestarts = 3)
        assertEquals("MIC", r.onFailure("no frames"))
        assertEquals("VOICE_RECOGNITION", r.onFailure("no frames"))
        assertEquals("VOICE_RECOGNITION", r.onFailure("no frames"))
        assertNull(r.onFailure("no frames"))
        assertTrue(r.backoffMs() in 250..4000)
    }

    @Test fun blockPcmReaderMatchesSamplesAcrossBlocksAndOffsets() {
        val f = File.createTempFile("rek", ".wav")
        try {
            val n = Mp4Audio.Pcm.BLOCK + 1000
            WavWriter(f, 48000).use { w -> w.write(FloatArray(n) { ((it % 200) - 100) / 32767f * 100f }) }
            Mp4Audio.Pcm(f, offset = 10, trim = 5).use { pcm ->
                assertEquals(0, pcm.at(9))
                assertEquals(((5 % 200) - 100) * 100, pcm.at(10))
                val idx = Mp4Audio.Pcm.BLOCK + 50L
                assertEquals((((idx - 10 + 5) % 200).toInt() - 100) * 100, pcm.at(idx))
                assertEquals(10L + n - 5, pcm.end)
                assertEquals(0, pcm.at(pcm.end))
            }
        } finally { f.delete() }
    }

    @Test fun returnsToSourceThatWorkedAndWaitsLongerOnIt() {
        val r = MicRecovery(listOf("MIC"), callChain = listOf("VOICE_RECOGNITION", "DEFAULT", "MIC"))
        r.setCall(true)
        assertNull(r.onSilenced(false, 0, inCall = true))
        assertEquals("VOICE_RECOGNITION", r.proven)
        assertNull(r.onSilenced(true, 1000, inCall = true))
        assertNull(r.onSilenced(true, 9000, inCall = true))
        assertEquals("DEFAULT", r.onSilenced(true, 10_100, inCall = true))
        assertNull(r.onSilenced(true, 10_200, inCall = true))
        assertEquals("VOICE_RECOGNITION", r.onSilenced(true, 16_300, inCall = true))
    }
}
