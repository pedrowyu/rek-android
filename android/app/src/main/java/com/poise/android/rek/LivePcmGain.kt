package com.poise.android.rek

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt

/** In-place gain/mute for signed 16-bit little-endian PCM; reports real post-fader peak. */
internal object LivePcmGain {
    fun process(pcm: ByteArray, gain: Float, muted: Boolean): Float? {
        val volume = if (muted) 0f else gain.takeIf { it.isFinite() }?.coerceIn(0f, 1.5f) ?: 1f
        var peak = 0
        for (i in 0 until pcm.size - 1 step 2) {
            val sample = ((pcm[i].toInt() and 255) or (pcm[i + 1].toInt() shl 8)).toShort().toInt()
            val out = (sample * volume).roundToInt().coerceIn(-32768, 32767)
            pcm[i] = out.toByte()
            pcm[i + 1] = (out shr 8).toByte()
            peak = maxOf(peak, abs(out))
        }
        return if (peak == 0) null else 20f * log10(peak / 32768f)
    }
}
