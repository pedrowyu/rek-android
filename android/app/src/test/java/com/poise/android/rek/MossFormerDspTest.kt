package com.poise.android.rek

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class MossFormerDspTest {
    @Test fun modelWindowFramesAreExact() {
        // The exported graph takes [1, 496, 180]: 4 s at 48 kHz, 40 ms frame, 8 ms hop.
        assertEquals(496, MossFormerDsp.frameCount(MossFormerDsp.MODEL_SAMPLES))
        assertEquals(961, MossFormerDsp.BINS)
        assertEquals(180, MossFormerDsp.FEATURES)
    }

    @Test fun fftRoundTrip() {
        val n = MossFormerDsp.WINDOW
        val re = DoubleArray(n) { sin(2 * PI * 440.0 * it / MossFormerDsp.RATE) }
        val im = DoubleArray(n)
        val original = re.copyOf()
        MossFormerDsp.fft(re, im, inverse = false)
        MossFormerDsp.fft(re, im, inverse = true)
        for (i in 0 until n) assertEquals(original[i], re[i] / n, 1e-9)
    }

    @Test fun stftIstftReconstructs() {
        val samples = FloatArray(MossFormerDsp.MODEL_SAMPLES) {
            (0.3 * sin(2 * PI * 220.0 * it / MossFormerDsp.RATE) +
                0.1 * sin(2 * PI * 1230.0 * it / MossFormerDsp.RATE)).toFloat()
        }
        val spec = MossFormerDsp.stft(samples)
        assertEquals(MossFormerDsp.MODEL_FRAMES, spec.frames)
        val back = MossFormerDsp.istft(spec, samples.size)
        var maxError = 0.0
        // Edges have near-zero window norm; check the steady middle.
        for (i in 4800 until samples.size - 4800) {
            maxError = maxOf(maxError, abs(samples[i] - back[i]).toDouble())
        }
        assertTrue("maxError=$maxError", maxError < 1e-3)
    }

    @Test fun zeroMaskSilences() {
        val samples = FloatArray(MossFormerDsp.MODEL_SAMPLES) { 0.2f }
        val spec = MossFormerDsp.stft(samples)
        MossFormerDsp.applyMask(spec, FloatArray(spec.frames * MossFormerDsp.BINS))
        val back = MossFormerDsp.istft(spec, samples.size)
        assertTrue(back.all { abs(it) < 1e-6f })
    }

    @Test fun featuresShapeAndFinite() {
        val samples = FloatArray(MossFormerDsp.MODEL_SAMPLES) {
            (0.2 * sin(2 * PI * 300.0 * it / MossFormerDsp.RATE)).toFloat()
        }
        val features = MossFormerDsp.features(samples)
        assertEquals(MossFormerDsp.MODEL_FRAMES * MossFormerDsp.FEATURES, features.size)
        assertTrue(features.all { it.isFinite() })
    }

    @Test fun windowStartsCoverWithOneSecondOverlap() {
        assertEquals(listOf(0), MossFormerCleaner.windowStarts(48000))
        assertEquals(listOf(0), MossFormerCleaner.windowStarts(MossFormerDsp.MODEL_SAMPLES))
        // 15 s needs starts at 0/3/6/9/12 s: the 9 s window only reaches 13 s, so a
        // fifth window at 12 s (running 1 s past the end) covers the tail.
        val starts = MossFormerCleaner.windowStarts(15 * 48000)
        assertEquals(listOf(0, 144000, 288000, 432000, 576000), starts)
        assertTrue(starts.last() + MossFormerDsp.MODEL_SAMPLES >= 15 * 48000)
        val hour = MossFormerCleaner.windowStarts(3600 * 48000)
        assertTrue(hour.last() + MossFormerDsp.MODEL_SAMPLES >= 3600 * 48000)
        for (i in 1 until hour.size) assertEquals(MossFormerCleaner.STEP, hour[i] - hour[i - 1])
    }

    @Test fun crossfadeWeightsSumToOneInOverlap() {
        // End of window A (not last) + start of window B (not first) must reconstruct flat.
        for (j in 0 until MossFormerCleaner.OVERLAP step 997) {
            val a = MossFormerCleaner.windowWeight(
                MossFormerDsp.MODEL_SAMPLES - MossFormerCleaner.OVERLAP + j, first = false, last = false)
            val b = MossFormerCleaner.windowWeight(j, first = false, last = false)
            assertEquals(1f, a + b, 1e-5f)
        }
        assertEquals(1f, MossFormerCleaner.windowWeight(0, first = true, last = false), 0f)
        assertEquals(1f, MossFormerCleaner.windowWeight(96000, first = false, last = false), 0f)
    }

    @Test fun galleryNameRoundTripsToIdSecond() {
        val id = 1765820000123L
        val name = RecordingTracksStore.galleryName(id, "_limpo")
        val parsed = RecordingTracksStore.idFromName(name)
        assertTrue(parsed != null && abs(parsed - id) < 1000)
        assertEquals(id, RecordingTracksStore.idFromName("${id}_rek.mp4"))
    }
}
