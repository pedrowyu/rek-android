package com.poise.android.rek

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack

/**
 * Beta7 voice monitoring: hear your own processed voice while recording.
 * Feedback guard: without headphones the speaker feeds the mic, so volume is
 * hard-capped low; with wired/BT/USB headset the full slider applies.
 * Non-blocking: frames are dropped if the track buffer is full (never stalls capture).
 */
class VoiceMonitor(context: Context, private val rate: Int) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private var track: AudioTrack? = null
    @Volatile var volume = 0.5f // 0..1 slider

    fun headsetConnected(): Boolean = runCatching {
        manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type in setOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        }
    }.getOrDefault(false)

    private fun ensure(): AudioTrack? {
        track?.let { return it }
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        if (min <= 0) return null
        val t = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(min, rate / 5 * 4)) // ~200 ms ceiling buffer
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
        }.getOrNull() ?: return null
        if (t.state != AudioTrack.STATE_INITIALIZED) { t.release(); return null }
        t.play(); track = t; return t
    }

    /** Feed one processed frame; safe from capture threads, drops instead of blocking. */
    fun write(frame: FloatArray, n: Int = frame.size) {
        val t = ensure() ?: return
        val cap = if (headsetConnected()) 1f else 0.25f // speaker feedback cap
        val v = (volume.coerceIn(0f, 1f) * cap)
        if (v <= 0.001f) return
        val buf = FloatArray(n) { (frame[it] * v).coerceIn(-1f, 1f) }
        runCatching { t.write(buf, 0, n, AudioTrack.WRITE_NON_BLOCKING) }
    }

    fun close() { runCatching { track?.pause(); track?.flush(); track?.release() }; track = null }
}
