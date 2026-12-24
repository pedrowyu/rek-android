package com.poise.android.rek

import android.media.AudioManager
import android.os.SystemClock

/** Same index-relative, capped rule as the recording volume follower. */
internal class LiveVolumeFollower {
    private var reference = -1
    fun reset() { reference = -1 }
    fun sample(index: Int, max: Int, muted: Boolean): Float {
        val current = index.coerceAtLeast(0)
        if (reference < 0) {
            reference = current
            return if (current == 0 || muted) 0f else 1f
        }
        if (current == 0 || muted) return 0f
        return (current.toFloat() / (if (reference == 0) max.coerceAtLeast(1) else reference)).coerceIn(0f, 1f)
    }
}

internal object LiveVolumeControl {
    fun mode(value: String?): String = if (value in setOf("BASIC", "MIX", "ADVANCED")) value!! else "MIX"
    fun effectiveGain(base: Float, phone: Float): Float =
        (base.takeIf { it.isFinite() } ?: 1f).coerceIn(0f, 1.5f) * phone.coerceIn(0f, 1f)
}

/** Session-local; called by the PCM path only. Never writes the Android or recording volumes.
 * Poll at most ten times a second, re-arm on entering phone mode, and keep references
 * when changing from Basic to Advanced. The call gain is used only for a real split track.
 */
internal class LivePhoneVolume(private val manager: AudioManager) {
    private val media = LiveVolumeFollower()
    private val call = LiveVolumeFollower()
    private var following = false
    private var nextPoll = 0L
    private var mediaGain = 1f
    private var callGain = 1f

    private fun poll(stream: Int, follower: LiveVolumeFollower, previous: Float): Float =
        runCatching {
            follower.sample(manager.getStreamVolume(stream), manager.getStreamMaxVolume(stream), manager.isStreamMute(stream))
        }.getOrDefault(previous)

    fun apply(settings: LiveStatus): LiveStatus {
        if (settings.audio == "mic" || settings.controlMode == "MIX") {
            following = false
            return settings
        }
        if (!following) {
            following = true
            media.reset(); call.reset(); nextPoll = 0L
            mediaGain = 1f; callGain = 1f
        }
        val now = SystemClock.elapsedRealtime()
        if (now >= nextPoll) {
            nextPoll = now + 100L
            mediaGain = poll(AudioManager.STREAM_MUSIC, media, mediaGain)
            if (settings.splitCall) callGain = poll(AudioManager.STREAM_VOICE_CALL, call, callGain)
        }
        return settings.copy(
            gameGain = LiveVolumeControl.effectiveGain(settings.gameGain, mediaGain),
            callGain = LiveVolumeControl.effectiveGain(settings.callGain, if (settings.splitCall) callGain else 1f)
        )
    }
}
