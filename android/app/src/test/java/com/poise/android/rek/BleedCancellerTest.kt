package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sin
import kotlin.random.Random

class BleedCancellerTest {
    @Test fun nlmsRemovesDelayedBleedKeepsVoice() {
        val rate = 48000; val n = rate * 6
        val rnd = Random(42)
        // Reference: music-like mixture; bleed = delayed, lowpassed, scaled copy.
        val ref = FloatArray(n) { i ->
            (0.4 * sin(2 * Math.PI * 220 * i / rate) + 0.3 * sin(2 * Math.PI * 553 * i / rate) +
                0.2 * (rnd.nextFloat() * 2 - 1)).toFloat()
        }
        val delay = 3840 // 80 ms speaker+room
        val voice = FloatArray(n) { i ->
            if (i in rate * 3 until rate * 5) (0.25 * sin(2 * Math.PI * 140 * i / rate)).toFloat() else 0f
        }
        val mic = FloatArray(n) { i ->
            var bleed = 0f
            if (i >= delay) bleed = 0.35f * ref[i - delay] + 0.15f * ref[maxOf(0, i - delay - 240)]
            voice[i] + bleed
        }
        // Pass 1 learn, pass 2 subtract (mirrors cancelFile): first second must be clean too.
        val f = BleedCanceller.Nlms()
        val refDelayed = FloatArray(n) { if (it >= delay) ref[it - delay] else 0f }
        // Mirror cancelFile: pass 1 learns, pass 2 adapts slowly under the
        // double-talk guard (step scaled by mic/ref block correlation).
        fun pass(input: FloatArray, guarded: Boolean): FloatArray {
            val out = input.copyOf(); var pos = 0
            while (pos < n) {
                val m = minOf(480, n - pos)
                val micBlock = out.copyOfRange(pos, pos + m)
                val refBlock = refDelayed.copyOfRange(pos, pos + m)
                val corr = BleedCanceller.blockCorrelation(micBlock, refBlock, m)
                val scale = if (!guarded) (if (corr > 0.65f) 1f else 0.02f)
                    else (corr * 0.2f).coerceIn(0.005f, 0.12f)
                f.process(micBlock, refBlock, m, scale)
                micBlock.copyInto(out, pos); pos += m
            }
            return out
        }
        pass(mic, guarded = false)
        val out = pass(mic, guarded = true)
        fun rms(x: FloatArray, a: Int, b: Int): Double {
            var s = 0.0; for (i in a until b) s += x[i].toDouble() * x[i]; return kotlin.math.sqrt(s / (b - a))
        }
        val bleedBefore = rms(mic, 0, rate); val bleedAfter = rms(out, 0, rate)
        assertTrue("first-second bleed $bleedBefore -> $bleedAfter", bleedAfter < bleedBefore * 0.25)
        val voiceBefore = rms(voice, rate * 3, rate * 5); val voiceAfter = rms(out, rate * 3, rate * 5)
        assertTrue("voice kept $voiceBefore -> $voiceAfter", voiceAfter > voiceBefore * 0.6)
    }
    @Test fun correlationDetectsBleedVsHeadphones() {
        val a = FloatArray(4800) { sin(it * 0.3).toFloat() }
        assertTrue(BleedCanceller.blockCorrelation(a, a, a.size) > 0.99f)
        val rnd = Random(7); val b = FloatArray(4800) { rnd.nextFloat() * 2 - 1 }
        assertTrue(BleedCanceller.blockCorrelation(a, b, a.size) < 0.1f)
    }
}
