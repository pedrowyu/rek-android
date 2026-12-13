package com.poise.android.rek

import android.app.*
import android.media.projection.MediaProjectionManager
import android.media.projection.MediaProjection
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.*
import android.os.*
import androidx.core.app.NotificationCompat
import com.poise.android.R
import com.poise.android.audio.*
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow

data class ProbeState(
    val active: Boolean = false, val inputDb: Float = -120f, val outputDb: Float = -120f,
    val route: String = "-", val silenced: Boolean? = null, val seconds: Long = 0,
    val message: String = "Idle", val raw: File? = null, val treated: File? = null, val video: File? = null, val internal: File? = null,
    val audioMode: String = "-", val playbackStatus: String = "-", val playbackDb: Float? = null
)

class MicService : Service() {
    companion object {
        const val START = "rek.mic.START"
        const val STOP = "rek.mic.STOP"
        const val CHANNEL = "rek_recording"
        val state = MutableStateFlow(ProbeState())
    }
    private val running = AtomicBoolean(false)
    private var worker: Thread? = null
    @Volatile private var currentRecord: AudioRecord? = null
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { running.set(false); return START_NOT_STICKY }
        if (intent?.action != START || worker != null) return START_NOT_STICKY
        if (!running.compareAndSet(false, true)) return START_NOT_STICKY
        val projectionData = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("projection", Intent::class.java) else @Suppress("DEPRECATION") intent.getParcelableExtra<Intent>("projection")
        val gain = intent.getFloatExtra("gain", 12f)
        val automatic = intent.getBooleanExtra("agc", true)
        val model = intent.getStringExtra("model") ?: "Off"
        val source = when (intent.getStringExtra("source")) { "UNPROCESSED" -> MediaRecorder.AudioSource.UNPROCESSED; "VOICE_RECOGNITION" -> MediaRecorder.AudioSource.VOICE_RECOGNITION; else -> MediaRecorder.AudioSource.MIC }
        val settings = VideoSettings(intent.getIntExtra("resolution", 1080), intent.getIntExtra("fps", 30), intent.getIntExtra("bitrate", 8))
        val playbackEnabled = intent.getBooleanExtra("playbackEnabled", true)
        val voiceMix = intent.getFloatExtra("voiceMix", 1f).coerceIn(0f, 1f)
        val gameMix = intent.getFloatExtra("gameMix", 0.65f).coerceIn(0f, 1f)
        state.value = ProbeState(active = true, message = "Starting")
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "REK recording", NotificationManager.IMPORTANCE_LOW))
            val stop = PendingIntent.getService(this, 1, Intent(this, MicService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
            val open = PendingIntent.getActivity(this, 2, Intent(this, RekActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val notification = NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_wave).setContentTitle("REK • Recording")
                .setContentText("Recording / Gravando")
                .setOngoing(true).setContentIntent(open)
                .addAction(R.drawable.ic_stop, "Stop / Parar", stop).build()
            if (Build.VERSION.SDK_INT >= 30) startForeground(2301, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or (if (projectionData != null) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0))
            else startForeground(2301, notification)
        } catch (e: Exception) {
            running.set(false); state.value = ProbeState(message = "Start failed: " + e.javaClass.simpleName); stopSelf(); return START_NOT_STICKY
        }
        worker = Thread({ capture(gain, automatic, model, source, projectionData, settings, playbackEnabled, voiceMix, gameMix) }, "REK microphone").also { it.start() }
        return START_NOT_STICKY
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun capture(gain: Float, automatic: Boolean, model: String, source: Int, projectionData: Intent?, settings: VideoSettings, playbackEnabled: Boolean, voiceMix: Float, gameMix: Float) {
        var record: AudioRecord? = null
        var denoiser: Denoiser? = null
        var rawWriter: WavWriter? = null
        var treatedWriter: WavWriter? = null
        var raw: File? = null
        var treated: File? = null
        var count = 0L
        var screen: ScreenCapture? = null
        var projection: MediaProjection? = null
        var playback: PlaybackCapture? = null
        var video: File? = null
        var internal: File? = null
        var micOffsetUs = 0L
        var delaySamples = 0
        var sampleRate = 48000
        var message = "Saved"
        var playbackStatus = if (playbackEnabled && projectionData != null) "Starting" else "Off"
        val audioManager = getSystemService(AudioManager::class.java)
        val handler = Handler(Looper.getMainLooper())
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
            denoiser = when (model) { "DF3" -> DF3Processor(this); "GTCRN" -> GTCRNProcessor(this); else -> null }
            val rate = denoiser?.sampleRate ?: 48000
            sampleRate = rate
            delaySamples = denoiser?.delaySamples ?: 0
            val size = denoiser?.frameSize ?: 480
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            check(min > 0) { "Audio format unavailable" }
            val r = AudioRecord.Builder().setAudioSource(source)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build())
                .setBufferSizeInBytes(maxOf(min, size * 4 * 8)).build()
            record = r
            currentRecord = r
            check(r.state == AudioRecord.STATE_INITIALIZED) { "Microphone unavailable" }
            val dir = File(filesDir, "recordings").apply { mkdirs() }
            val id = System.currentTimeMillis()
            val rawFile = File(dir, "${id}_original.wav")
            val treatedFile = File(dir, "${id}_treated.wav")
            raw = rawFile; treated = treatedFile
            val w1 = WavWriter(rawFile, rate); rawWriter = w1
            val w2 = WavWriter(treatedFile, rate); treatedWriter = w2
            val processor = MicGain(gain, automatic)
            val frame = FloatArray(size)
            if (projectionData != null) {
                val mp = getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, projectionData)
                projection = mp
                mp.registerCallback(object : MediaProjection.Callback() { override fun onStop() { running.set(false) } }, handler)
                val capture = ScreenCapture(this, mp, File(dir, "${id}_screen.mp4"), settings)
                screen = capture
                capture.start()
                if (playbackEnabled) {
                    playback = runCatching { PlaybackCapture(mp, rate, File(dir, "${id}_internal.wav"), capture.startedNs).also { it.start() } }.getOrNull()
                    playbackStatus = if (playback == null) "Unavailable" else "Capturing permitted usages"
                }
            }
            r.startRecording()
            micOffsetUs = screen?.let { ((SystemClock.elapsedRealtimeNanos() - it.startedNs) / 1000L).coerceAtLeast(0L) } ?: 0L
            check(r.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone could not start" }
            var nextUpdate = 0L
            while (running.get() && count < rate * 600L) {
                var pos = 0
                while (pos < size && running.get()) {
                    val n = r.read(frame, pos, size - pos, AudioRecord.READ_NON_BLOCKING)
                    if (!running.get()) break
                    check(n >= 0) { "AudioRecord read error $n" }
                    if (n == 0) Thread.sleep(4) else pos += n
                }
                if (pos != size) break
                val inputDb = AudioMath.db(AudioMath.rms(frame))
                w1.write(frame)
                val filtered = denoiser?.processFrame(frame) ?: frame
                val output = processor.process(filtered)
                w2.write(output)
                count += size
                val now = SystemClock.elapsedRealtime()
                if (now >= nextUpdate) {
                    val config = r.activeRecordingConfiguration
                    val device = config?.audioDevice ?: r.routedDevice
                    state.value = ProbeState(true, inputDb, AudioMath.db(AudioMath.rms(output)),
                        device?.productName?.toString() ?: "Unknown", config?.isClientSilenced,
                        count / rate, "Recording", audioMode = when (audioManager.mode) { AudioManager.MODE_IN_COMMUNICATION -> "IN_COMMUNICATION"; AudioManager.MODE_IN_CALL -> "IN_CALL"; AudioManager.MODE_NORMAL -> "NORMAL"; else -> audioManager.mode.toString() }, playbackStatus = playbackStatus, playbackDb = playback?.lastDb)
                    nextUpdate = now + 250
                }
            }
        } catch (e: Exception) {
            message = "Capture failed: " + (e.message ?: e.javaClass.simpleName)
        } finally {
            running.set(false)
            val capture = screen
            val screenFile = capture?.finish()
            val internalCapture = playback
            internal = internalCapture?.finish()
            runCatching { projection?.stop() }
            currentRecord = null
            runCatching { record?.stop() }; runCatching { record?.release() }; runCatching { denoiser?.close() }
            val ok1 = runCatching { rawWriter?.close() }.isSuccess
            val ok2 = runCatching { treatedWriter?.close() }.isSuccess
            val saved = count > 0 && ok1 && ok2
            if (!saved) { raw?.delete(); treated?.delete(); if (!ok1 || !ok2) message = "File finalization failed" }
            if (screenFile != null) {
                if (saved && treated != null) {
                    state.value = state.value.copy(message = "Finalizing MP4")
                    val finalFile = File(screenFile.parentFile, screenFile.name.replace("_screen.mp4", "_rek.mp4"))
                    try {
                        Mp4Audio.join(screenFile, treated!!, internal, sampleRate, micOffsetUs, delaySamples, internalCapture?.offsetUs ?: 0L, finalFile, voiceMix, gameMix)
                        video = finalFile; screenFile.delete()
                    } catch (e: Exception) {
                        finalFile.delete(); video = screenFile; message = "Audio mux failed; video only: " + e.javaClass.simpleName
                    }
                } else { video = screenFile; message = "Screen saved without microphone" }
            }
            val last = state.value
            handler.post {
                worker = null
                state.value = last.copy(active = false, message = message, raw = if (saved) raw else null, treated = if (saved) treated else null, video = video, internal = internal, playbackStatus = if (playbackEnabled && projectionData != null && internal == null) "Unavailable or no data" else playbackStatus)
                stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
            }
        }
    }
    override fun onDestroy() { running.set(false); super.onDestroy() }
}
