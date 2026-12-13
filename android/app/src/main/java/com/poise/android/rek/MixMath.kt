package com.poise.android.rek

object MixMath {
    /** Mix independent source levels, apply the master level, soft saturation above 90% full scale. */
    fun sample(voice: Int, playback: Int, voiceLevel: Float, playbackLevel: Float, master: Float = 1f): Short {
        val x = (voice * voiceLevel.coerceIn(0f, 1.5f) + playback * playbackLevel.coerceIn(0f, 1.5f)) * master.coerceIn(0f, 1.5f) / 32767f
        val a = kotlin.math.abs(x)
        val y = if (a <= 0.9f) a else 0.9f + 0.1f * ((a - 0.9f) / (a - 0.8f))
        return (kotlin.math.sign(x) * y * 32767f).toInt().coerceIn(-32767, 32767).toShort()
    }
}
