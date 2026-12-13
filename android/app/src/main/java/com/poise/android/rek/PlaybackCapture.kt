package com.poise.android.rek

import android.media.*
import android.media.projection.MediaProjection
import android.os.SystemClock
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Only captures playback usages permitted by Android and the source app. */
class PlaybackCapture(private val projection: MediaProjection, private val rate: Int,
                      private val file: File, private val videoStartNs: Long) {
    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    fun setPaused(value: Boolean) { paused.set(value) }
    private var worker: Thread? = null
    private var record: AudioRecord? = null
    @Volatile private var valid = false
    @Volatile var lastDb: Float? = null
        private set
    @Volatile var offsetUs = 0L
        private set

    @android.annotation.SuppressLint("MissingPermission")
    fun start() {
        try {
            val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            check(min > 0)
            val r = AudioRecord.Builder().setAudioPlaybackCaptureConfig(config)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build())
                .setBufferSizeInBytes(maxOf(min, rate / 5 * 4)).build()
            record = r
            check(r.state == AudioRecord.STATE_INITIALIZED)
            r.startRecording()
            check(r.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            offsetUs = ((SystemClock.elapsedRealtimeNanos() - videoStartNs) / 1000L).coerceAtLeast(0L)
            running.set(true)
            worker = Thread({
                try {
                    WavWriter(file, rate).use { writer ->
                        val buffer = FloatArray(rate / 100)
                        var samples = 0L
                        while (running.get()) {
                            val n = r.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
                            if (n < 0) break
                            if (n > 0) { val frame = if (n == buffer.size) buffer else buffer.copyOf(n); lastDb = AudioMath.db(AudioMath.rms(frame)); if (!paused.get()) { writer.write(frame); samples += n } }
                            else Thread.sleep(5)
                        }
                        valid = samples > 0
                    }
                } catch (_: Exception) { valid = false }
                finally { runCatching { r.stop() }; runCatching { r.release() } }
            }, "REK playback").also { it.start() }
        } catch (e: Exception) {
            runCatching { record?.release() }; file.delete(); throw e
        }
    }
    fun finish(): File? {
        running.set(false)
        runCatching { worker?.join(3000) }
        if (worker?.isAlive == true) return null
        return if (valid && file.length() > 44) file else { file.delete(); null }
    }
}
