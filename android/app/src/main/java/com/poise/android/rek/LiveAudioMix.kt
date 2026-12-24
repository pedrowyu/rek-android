package com.poise.android.rek

import kotlin.math.abs
import kotlin.math.roundToInt

/** Bounded inter-source FIFO: drop stale voice on overflow, pad underrun with silence. */
internal class LiveVoiceRing(private val capacity: Int = 9600) {
    private val buffer = FloatArray(capacity)
    private var head = 0
    private var size = 0
    @Synchronized fun offer(samples: FloatArray) {
        for (sample in samples) {
            if (size == capacity) { head = (head + 1) % capacity; size-- }
            buffer[(head + size) % capacity] = sample
            size++
        }
    }
    @Synchronized fun take(count: Int): FloatArray = FloatArray(count).also { out ->
        val n = minOf(count, size)
        repeat(n) { i -> out[i] = buffer[head]; head = (head + 1) % capacity }
        size -= n
    }
    @Synchronized fun clear() { head = 0; size = 0 }
}

internal data class LiveMixLevels(val voice: Float?, val game: Float?, val master: Float?, val clipped: Boolean)

/** Stereo playback + centered mono voice, encoded once for live and local MP4. */
internal object LiveAudioMix {
    private fun gain(value: Float, muted: Boolean) = if (muted) 0f else
        value.takeIf { it.isFinite() }?.coerceIn(0f, 1.5f) ?: 1f
    private fun db(peak: Float) = if (peak <= 0f) null else AudioMath.db(peak)
    fun pcmAt(data: ByteArray, index: Int): Float =
        ((data[index].toInt() and 255) or (data[index + 1].toInt() shl 8)).toShort() / 32768f
    private fun write(data: ByteArray, index: Int, value: Float) {
        val x = (value.coerceIn(-1f, 32767f / 32768f) * 32768f).roundToInt()
        data[index] = x.toByte()
        data[index + 1] = (x shr 8).toByte()
    }
    fun mix(data: ByteArray, voice: FloatArray?, voiceGain: Float, voiceMuted: Boolean,
            gameGain: Float, gameMuted: Boolean, masterGain: Float, masterMuted: Boolean, media: FloatArray? = null, mediaStereo: Boolean = false): LiveMixLevels {
        val vg = gain(voiceGain, voiceMuted)
        val gg = gain(gameGain, gameMuted)
        val mg = gain(masterGain, masterMuted)
        var vp = 0f; var gp = 0f; var mp = 0f; var clip = false
        for (i in 0 until data.size / 4) {
            val v = (voice?.getOrNull(i) ?: 0f).let { if (it.isFinite()) it else 0f } * vg
            vp = maxOf(vp, abs(v))
            for (channel in 0..1) {
                val pos = i * 4 + channel * 2
                val game = pcmAt(data, pos) * gg
                gp = maxOf(gp, abs(game))
                val mediaIndex=if(mediaStereo)i*2+channel else i
                val mix = (v + game + (media?.getOrNull(mediaIndex)?.takeIf { it.isFinite() } ?: 0f)) * mg
                clip = clip || abs(mix) >= 1f
                mp = maxOf(mp, abs(mix).coerceAtMost(1f))
                write(data, pos, mix)
            }
        }
        return LiveMixLevels(if (voice != null) db(vp) else null, db(gp), db(mp), clip)
    }
    fun mono(data: ByteArray, voice: FloatArray, voiceGain: Float, voiceMuted: Boolean,
             masterGain: Float, masterMuted: Boolean, media: FloatArray? = null): LiveMixLevels {
        val vg = gain(voiceGain, voiceMuted); val mg = gain(masterGain, masterMuted)
        var vp = 0f; var mp = 0f; var clip = false
        for (i in 0 until data.size / 2) {
            val v = (voice.getOrNull(i) ?: 0f).let { if (it.isFinite()) it else 0f } * vg
            vp = maxOf(vp, abs(v))
            val mix = (v + (media?.getOrNull(i)?.takeIf { it.isFinite() } ?: 0f)) * mg
            clip = clip || abs(mix) >= 1f
            mp = maxOf(mp, abs(mix).coerceAtMost(1f))
            write(data, i * 2, mix)
        }
        return LiveMixLevels(db(vp), null, db(mp), clip)
    }
}
