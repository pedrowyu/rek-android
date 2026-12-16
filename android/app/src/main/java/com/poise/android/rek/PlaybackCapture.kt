package com.poise.android.rek

import android.media.*
import android.media.projection.MediaProjection
import android.os.SystemClock
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Only captures playback usages permitted by Android and the source app (media, game, unknown).
 * Call audio (USAGE_VOICE_COMMUNICATION) is not capturable by ordinary apps.
 * Gaps (no playback, stalls) are filled with silence so game audio stays aligned with video.
 */
class PlaybackCapture(private val projection: MediaProjection, private val rate: Int,
                      private val file: File, private val videoStartNs: Long) {
    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    @Volatile private var pausedAt = 0L
    @Volatile private var pausedTotal = 0L
    @Synchronized fun setPaused(value: Boolean) {
        if (paused.get() == value) return
        val now = SystemClock.elapsedRealtime()
        if (value) pausedAt = now else pausedTotal += now - pausedAt
        paused.set(value)
    }
    private var worker: Thread? = null
    private var record: AudioRecord? = null
    @Volatile private var valid = false
    @Volatile var lastDb: Float? = null
        private set
    /** Beta 22 mixer: highest true peak since the last read (read + reset by MicService's
     *  ~50 ms mixer-levels tick). This stays the single game channel without Shizuku. */
    private val peakDb = java.util.concurrent.atomic.AtomicReference(-120f)
    fun consumePeakDb(): Float = peakDb.getAndSet(-120f)
    @Volatile var offsetUs = 0L
        private set
    @Volatile var paddedMs = 0L
        private set
    @Volatile var hadSignal = false
        private set
    /** Active level of the captured track, measured live for automatic balance. */
    val level = LevelTracker(rate)
    @Volatile var sessionId = -1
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
                .setBufferSizeInBytes(maxOf(min, rate / 2 * 4)).build()
            record = r
            check(r.state == AudioRecord.STATE_INITIALIZED)
            sessionId = r.audioSessionId
            r.startRecording()
            check(r.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val startMs = SystemClock.elapsedRealtime()
            offsetUs = ((SystemClock.elapsedRealtimeNanos() - videoStartNs) / 1000L).coerceAtLeast(0L)
            running.set(true)
            worker = Thread({
                try {
                    WavWriter(file, rate).use { writer ->
                        val buffer = FloatArray(rate / 100)
                        val silence = FloatArray(rate / 10)
                        val aligner = TimelineAligner(rate)
                        var nextAlign = 0L
                        while (running.get()) {
                            val n = r.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
                            if (n < 0) break
                            if (n > 0) {
                                val frame = if (n == buffer.size) buffer else buffer.copyOf(n)
                                val db = AudioMath.db(AudioMath.rms(frame)); lastDb = db
                                val pk = AudioMath.db(AudioMath.peak(frame)); peakDb.updateAndGet { maxOf(it, pk) }
                                if (db > -70f) hadSignal = true
                                if (!paused.get()) { writer.write(frame); aligner.advance(n.toLong()); level.add(frame) }
                            } else Thread.sleep(5)
                            val now = SystemClock.elapsedRealtime()
                            if (now >= nextAlign && !paused.get()) {
                                var missing = aligner.pad(now - startMs - pausedTotal)
                                while (missing > 0) {
                                    val k = minOf(missing, silence.size.toLong()).toInt()
                                    writer.write(if (k == silence.size) silence else FloatArray(k)); aligner.advance(k.toLong(), true); missing -= k
                                }
                                paddedMs = aligner.padded * 1000 / rate
                                nextAlign = now + 100
                            }
                        }
                        valid = aligner.written > 0
                    }
                } catch (_: Exception) { valid = false }
                finally { runCatching { r.stop() }; runCatching { r.release() } }
            }, "REK playback").also { it.priority = Thread.MAX_PRIORITY; it.start() }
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
