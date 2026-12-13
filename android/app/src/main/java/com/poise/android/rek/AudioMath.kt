package com.poise.android.rek

import kotlin.math.*

object AudioMath {
    fun db(ratio: Float): Float = if (ratio > 0f) (20 * log10(ratio.toDouble())).toFloat().coerceAtLeast(-120f) else -120f
    fun linear(db: Float): Float = 10.0.pow(db / 20.0).toFloat()
    fun rms(x: FloatArray): Float = sqrt(x.fold(0.0) { sum, v -> sum + v.toDouble() * v } / x.size.coerceAtLeast(1)).toFloat()
    fun peak(x: FloatArray): Float = x.maxOfOrNull { abs(it) } ?: 0f
}

class MicGain(private val maxDb: Float, private val automatic: Boolean) {
    private var smoothedDb = 0f
    fun process(samples: FloatArray): FloatArray {
        val level = AudioMath.db(AudioMath.rms(samples))
        val cap = maxDb.coerceIn(0f, 30f)
        val target = if (!automatic) cap else if (level < -60f) 0f else (-20f - level).coerceIn(0f, cap)
        smoothedDb = if (automatic) smoothedDb + (target - smoothedDb) * (if (target < smoothedDb) 0.25f else 0.025f) else target
        val gain = AudioMath.linear(smoothedDb)
        // Frame peak limiter: reduce all samples equally rather than clipping waveform peaks.
        val safeGain = min(gain, 0.95f / AudioMath.peak(samples).coerceAtLeast(1e-9f))
        return FloatArray(samples.size) { (samples[it] * safeGain).coerceIn(-0.95f, 0.95f) }
    }
}
