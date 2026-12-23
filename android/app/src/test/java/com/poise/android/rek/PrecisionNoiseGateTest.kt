package com.poise.android.rek

import kotlin.math.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PrecisionNoiseGateTest {
    private val sr = 48000

    /** Voice-like bursts (harmonic) over constant broadband hiss, like Pedro's solo room. */
    private fun signal(): FloatArray {
        val rnd = Random(1)
        val x = FloatArray(sr * 6)
        for (i in x.indices) {
            val t = i.toDouble() / sr
            var v = (rnd.nextFloat() - 0.5f) * 0.02f // hiss ~ -45 dBFS
            if (t in 1.0..2.0 || t in 3.0..4.5) {
                v += (0.25 * sin(2 * PI * 180 * t) * (0.6 + 0.4 * sin(2 * PI * 5 * t)) +
                      0.12 * sin(2 * PI * 720 * t)).toFloat()
            }
            x[i] = v
        }
        return x
    }

    private fun run(gate: PrecisionNoiseGate, x: FloatArray, frame: Int = 512): FloatArray {
        val out = FloatArray(x.size)
        var pos = 0
        while (pos < x.size) {
            val n = min(frame, x.size - pos)
            gate.process(x.copyOfRange(pos, pos + n)).copyInto(out, pos)
            pos += n
        }
        return out
    }

    private fun rmsDb(x: FloatArray, fromS: Double, toS: Double): Float =
        AudioMath.db(AudioMath.rms(x.copyOfRange((fromS * sr).toInt(), (toS * sr).toInt())))

    @Test fun hissInPausesDropsHardVoiceUntouched() {
        val x = signal()
        val y = run(PrecisionNoiseGate(sr, GateIntensity.STRONG), x)
        // Pauses after calibration: hiss must fall at least 12 dB
        assertTrue("pause hiss ${rmsDb(x, 2.3, 2.9)} -> ${rmsDb(y, 2.3, 2.9)}",
            rmsDb(y, 2.3, 2.9) < rmsDb(x, 2.3, 2.9) - 12f)
        assertTrue("late pause ${rmsDb(x, 5.0, 5.9)} -> ${rmsDb(y, 5.0, 5.9)}",
            rmsDb(y, 5.0, 5.9) < rmsDb(x, 5.0, 5.9) - 12f)
        // Voice bursts keep their level (not robotized / not cut)
        assertTrue("voice ${rmsDb(x, 1.2, 1.8)} -> ${rmsDb(y, 1.2, 1.8)}",
            abs(rmsDb(y, 1.2, 1.8) - rmsDb(x, 1.2, 1.8)) < 1.5f)
        assertTrue("voice2 ${rmsDb(x, 3.2, 4.3)} -> ${rmsDb(y, 3.2, 4.3)}",
            abs(rmsDb(y, 3.2, 4.3) - rmsDb(x, 3.2, 4.3)) < 1.5f)
    }

    @Test fun standardIsGentlerThanStrong() {
        val x = signal()
        val std = run(PrecisionNoiseGate(sr, GateIntensity.STANDARD), x)
        val strong = run(PrecisionNoiseGate(sr, GateIntensity.STRONG), x)
        assertTrue(rmsDb(strong, 5.0, 5.9) <= rmsDb(std, 5.0, 5.9) + 0.5f)
        assertTrue("standard still gates", rmsDb(std, 5.0, 5.9) < rmsDb(x, 5.0, 5.9) - 8f)
    }

    @Test fun offIsPassthroughAndOddFramesWork() {
        val x = signal()
        assertArrayEquals(x, PrecisionNoiseGate(sr, GateIntensity.OFF).process(x), 0f)
        val y = run(PrecisionNoiseGate(sr, GateIntensity.STANDARD), x, frame = 480)
        assertEquals(x.size, y.size)
        assertTrue(y.all { it.isFinite() })
    }

    @Test fun quietSpeechStillOpens() {
        // Quiet voice (-38 dBFS) over hiss: gate must not eat it after calibration
        val rnd = Random(2)
        val x = FloatArray(sr * 5)
        for (i in x.indices) {
            val t = i.toDouble() / sr
            var v = (rnd.nextFloat() - 0.5f) * 0.008f
            if (t in 2.0..3.5) v += (0.02 * sin(2 * PI * 200 * t) + 0.01 * sin(2 * PI * 800 * t)).toFloat()
            x[i] = v
        }
        val y = run(PrecisionNoiseGate(sr, GateIntensity.STANDARD), x)
        assertTrue("quiet voice ${rmsDb(x, 2.3, 3.3)} -> ${rmsDb(y, 2.3, 3.3)}",
            rmsDb(y, 2.3, 3.3) > rmsDb(x, 2.3, 3.3) - 3f)
    }
}
