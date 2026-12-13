package com.poise.android.rek

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.*
import android.media.projection.*
import android.os.*
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.poise.android.R
import com.poise.android.audio.*
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow

data class ProbeState(
    val active: Boolean = false, val inputDb: Float = -120f, val outputDb: Float = -120f,
    val route: String = "-", val silenced: Boolean? = null, val seconds: Long = 0,
    val message: String = "Idle", val raw: File? = null, val treated: File? = null,
    val video: File? = null, val internal: File? = null, val audioMode: String = "-",
    val playbackStatus: String = "-", val playbackDb: Float? = null,
    val micStatus: String = "-", val paused: Boolean = false, val screenReady: Boolean = false,
    val finalizing: Boolean = false, val micMuted: Boolean = false, val report: String? = null
)

class MicService : Service() {
    companion object {
        const val START = "rek.mic.START"
        const val STOP = "rek.mic.STOP"
        const val PAUSE = "rek.mic.PAUSE"
        const val MUTE = "rek.mic.MUTE"
        const val CHANNEL = "rek_recording"
        val state = MutableStateFlow(ProbeState())
    }
    private val running = AtomicBoolean(false)
    private val pauseWanted = AtomicBoolean(false)
    private val muteWanted = AtomicBoolean(false)
    private var hasMic = false
    private var hasScreen = false
    private var worker: Thread? = null
    private var overlay: FloatingControls? = null
    private val main = Handler(Looper.getMainLooper())
    override fun onBind(intent: Intent?) = null
    private fun togglePause() {
        if (running.get() && state.value.screenReady) pauseWanted.set(!pauseWanted.get())
    }
    private fun toggleMute() {
        if (!running.get() || !hasMic) return
        val muted = !muteWanted.get(); muteWanted.set(muted)
        state.value = state.value.copy(micMuted = muted)
        getSystemService(NotificationManager::class.java).notify(2301, notification(state.value.paused, hasScreen))
        overlay?.update(state.value.paused, muted)
    }
    private fun notification(paused: Boolean, screen: Boolean): Notification {
        fun action(code: Int, name: String) = PendingIntent.getService(this, code,
            Intent(this, MicService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 3, Intent(this, RekActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_wave)
            .setContentTitle("REK • " + if (paused) "Pausado / Paused" else "Gravando / Recording")
            .setOngoing(true).setContentIntent(open).setOnlyAlertOnce(true)
            .addAction(R.drawable.ic_stop, "Parar / Stop", action(1, STOP))
        if (screen) builder.addAction(R.drawable.ic_wave, if (paused) "Continuar / Resume" else "Pausar / Pause", action(2, PAUSE))
        if (hasMic) builder.addAction(R.drawable.ic_wave, if (muteWanted.get()) "Ativar voz / Unmute" else "Mutar voz / Mute", action(4, MUTE))
        return builder.build()
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { running.set(false); return START_NOT_STICKY }
        if (intent?.action == PAUSE) { togglePause(); return START_NOT_STICKY }
        if (intent?.action == MUTE) { toggleMute(); return START_NOT_STICKY }
        if (intent?.action != START || worker != null || !running.compareAndSet(false, true)) return START_NOT_STICKY
        @Suppress("DEPRECATION")
        val data = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("projection", Intent::class.java) else intent.getParcelableExtra<Intent>("projection")
        val mic = intent.getBooleanExtra("micEnabled", true) || data == null
        val playback = intent.getBooleanExtra("playbackEnabled", true)
        val gain = intent.getFloatExtra("gain", 12f)
        val agc = intent.getBooleanExtra("agc", true)
        val model = intent.getStringExtra("model") ?: "Off"
        val source = when (intent.getStringExtra("source")) {
            "UNPROCESSED" -> MediaRecorder.AudioSource.UNPROCESSED
            "VOICE_RECOGNITION" -> MediaRecorder.AudioSource.VOICE_RECOGNITION
            else -> MediaRecorder.AudioSource.MIC
        }
        val settings = VideoSettings(intent.getIntExtra("resolution", 1080), intent.getIntExtra("fps", 30), intent.getIntExtra("bitrate", 8), intent.getStringExtra("codec") ?: "H264")
        val voiceMix = intent.getFloatExtra("voiceMix", 1f)
        val gameMix = intent.getFloatExtra("gameMix", 0.65f)
        pauseWanted.set(false); muteWanted.set(false); hasMic = mic; hasScreen = data != null
        state.value = ProbeState(active = true, message = "Starting")
        try {
            getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "REK recording", NotificationManager.IMPORTANCE_LOW))
            var type = if (data != null) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
            if (mic) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (Build.VERSION.SDK_INT >= 30) startForeground(2301, notification(false, data != null), type)
            else startForeground(2301, notification(false, data != null))
            if (intent.getBooleanExtra("floating", false) && Settings.canDrawOverlays(this)) {
                overlay = FloatingControls(this, ::togglePause, { running.set(false) }, if (mic) ::toggleMute else null, data != null)
                runCatching { overlay?.show() }
            }
        } catch (e: Exception) {
            running.set(false); state.value = ProbeState(message = "Start failed: " + e.javaClass.simpleName); stopSelf(); return START_NOT_STICKY
        }
        worker = Thread({ capture(data, mic, playback, source, model, gain, agc, settings, voiceMix, gameMix) }, "REK capture").also { it.start() }
        return START_NOT_STICKY
    }
    @android.annotation.SuppressLint("MissingPermission")
    private fun capture(data: Intent?, micEnabled: Boolean, playbackEnabled: Boolean, source: Int, model: String,
                        gain: Float, agc: Boolean, settings: VideoSettings, voiceMix: Float, gameMix: Float) {
        var projection: MediaProjection? = null
        var screen: ScreenCapture? = null
        var playback: PlaybackCapture? = null
        var record: AudioRecord? = null
        var denoiser: Denoiser? = null
        var rawWriter: WavWriter? = null
        var treatedWriter: WavWriter? = null
        var raw: File? = null
        var treated: File? = null
        var internal: File? = null
        var video: File? = null
        var count = 0L
        var rate = 48000
        var frameSize = 480
        var delay = 0
        var micOffset = 0L
        var paused = false
        var pausedMs = 0L
        var pauseAt = 0L
        var message = "Saved"
        var micStatus = if (micEnabled) "Starting" else "Off"
        var playbackStatus = if (playbackEnabled && data != null) "Starting" else "Off"
        val manager = getSystemService(AudioManager::class.java)
        val dir = File(filesDir, "recordings").apply { mkdirs() }
        val id = System.currentTimeMillis()
        val diagnostic = CallDiagnostic()
        try {
            if (micEnabled) {
                denoiser = try { when (model) { "DF3" -> DF3Processor(this); "GTCRN" -> GTCRNProcessor(this); else -> null } }
                catch (_: Exception) { micStatus = "AI unavailable; raw gain only"; null }
                catch (_: LinkageError) { micStatus = "AI unavailable; raw gain only"; null }
                rate = denoiser?.sampleRate ?: 48000
                frameSize = denoiser?.frameSize ?: 480
                delay = denoiser?.delaySamples ?: 0
            }
            if (data != null) {
                val mp = getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, data)
                projection = mp
                mp.registerCallback(object : MediaProjection.Callback() { override fun onStop() { running.set(false) } }, main)
                val sc = ScreenCapture(this, mp, File(dir, "${id}_screen.mp4"), settings)
                screen = sc; sc.start()
                if (playbackEnabled) {
                    playback = runCatching { PlaybackCapture(mp, rate, File(dir, "${id}_internal.wav"), sc.startedNs).also { it.start() } }.getOrNull()
                    playbackStatus = if (playback == null) "Unavailable" else "Capturing permitted media"
                }
            }
            if (micEnabled) {
                try {
                    val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
                    check(min > 0)
                    val r = AudioRecord.Builder().setAudioSource(source).setAudioFormat(AudioFormat.Builder()
                        .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build())
                        .setBufferSizeInBytes(maxOf(min, frameSize * 32)).build()
                    record = r
                    check(r.state == AudioRecord.STATE_INITIALIZED)
                    r.startRecording()
                    check(r.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    micOffset = screen?.let { ((SystemClock.elapsedRealtimeNanos() - it.startedNs) / 1000L).coerceAtLeast(0L) } ?: 0
                    val rf = File(dir, "${id}_original.wav"); raw = rf; rawWriter = WavWriter(rf, rate)
                    val tf = File(dir, "${id}_treated.wav"); treated = tf; treatedWriter = WavWriter(tf, rate)
                    if (micStatus == "Starting") micStatus = "Capturing"
                } catch (e: Exception) {
                    runCatching { record?.release() }; record = null
                    micStatus = "Unavailable: " + e.javaClass.simpleName
                    if (screen == null) throw e
                }
            }
            val started = SystemClock.elapsedRealtime()
            var nextUpdate = 0L
            var lastRead = started
            val processor = MicGain(gain, agc)
            val frame = FloatArray(frameSize)
            var pos = 0
            var input = -120f
            var output = -120f
            while (running.get()) {
                val now = SystemClock.elapsedRealtime()
                val elapsed = now - started - pausedMs - if (paused) now - pauseAt else 0L
                if (elapsed >= 600000L || now - started >= 900000L) break
                val sc = screen
                if (sc != null && pauseWanted.get() != paused) {
                    if (pauseWanted.get()) {
                        playback?.setPaused(true); sc.pause(); pauseAt = now; paused = true
                    } else {
                        sc.resume(); playback?.setPaused(false); pausedMs += now - pauseAt; paused = false
                    }
                    pos = 0
                    val pausedNow = paused
                    main.post { getSystemService(NotificationManager::class.java).notify(2301, notification(pausedNow, true)); overlay?.update(pausedNow, muteWanted.get()) }
                }
                val r = record
                if (r != null) {
                    val n = r.read(frame, pos, frame.size - pos, AudioRecord.READ_NON_BLOCKING)
                    if (n > 0) { pos += n; lastRead = now }
                    else if (n < 0 || now - lastRead > 5000) {
                        micStatus = "Unavailable: no microphone frames"
                        runCatching { r.stop() }; runCatching { r.release() }; record = null; pos = 0
                        if (screen == null) break
                    } else Thread.sleep(4)
                    if (pos == frame.size) {
                        if (!paused) {
                            val muted = muteWanted.get()
                            input = if (muted) -120f else AudioMath.db(AudioMath.rms(frame))
                            val recorded = if (muted) FloatArray(frame.size) else frame
                            rawWriter?.write(recorded)
                            val filtered = denoiser?.processFrame(recorded) ?: recorded
                            val processed = if (muted) FloatArray(frame.size) else processor.process(filtered)
                            treatedWriter?.write(processed)
                            output = AudioMath.db(AudioMath.rms(processed)); count += frame.size
                            if (!muted) diagnostic.observe(input, output, frame.size)
                        }
                        pos = 0
                    }
                } else Thread.sleep(20)
                if (now >= nextUpdate) {
                    val config = runCatching { record?.activeRecordingConfiguration }.getOrNull()
                    val route = config?.audioDevice ?: record?.routedDevice
                    val status = if (config?.isClientSilenced == true) "Silenced by Android" else micStatus
                    if (!paused && !muteWanted.get()) diagnostic.observeSystem(manager.mode, config?.isClientSilenced, route?.type, playback?.lastDb)
                    state.value = ProbeState(active = true, inputDb = input, outputDb = output, route = route?.productName?.toString() ?: "-",
                        silenced = config?.isClientSilenced, seconds = elapsed.coerceAtLeast(0) / 1000,
                        message = if (paused) "Paused" else "Recording",
                        audioMode = when(manager.mode) { AudioManager.MODE_IN_COMMUNICATION -> "IN_COMMUNICATION"; AudioManager.MODE_IN_CALL -> "IN_CALL"; AudioManager.MODE_NORMAL -> "NORMAL"; else -> manager.mode.toString() },
                        playbackStatus = playbackStatus, playbackDb = playback?.lastDb, micStatus = status, paused = paused, screenReady = sc != null, micMuted = muteWanted.get())
                    nextUpdate = now + 250
                }
            }
        } catch (e: Exception) { message = "Capture failed: " + (e.message ?: e.javaClass.simpleName) }
        finally {
            running.set(false)
            state.value = state.value.copy(finalizing = true, screenReady = false, message = "Finalizing")
            main.post { overlay?.close(); overlay = null }
            val screenFile = screen?.finish()
            internal = playback?.finish()
            runCatching { projection?.stop() }
            runCatching { record?.stop() }; runCatching { record?.release() }; runCatching { denoiser?.close() }
            val saved = runCatching { rawWriter?.close() }.isSuccess and runCatching { treatedWriter?.close() }.isSuccess && count > 0
            if (!saved) { raw?.delete(); treated?.delete() }
            if (screenFile != null) {
                if (saved || internal != null) {
                    val final = File(dir, "${id}_rek.mp4")
                    try {
                        Mp4Audio.join(screenFile, if (saved) treated else null, internal, rate, micOffset, delay, playback?.offsetUs ?: 0, final, voiceMix, gameMix)
                        video = final; screenFile.delete()
                    } catch (e: Exception) { final.delete(); video = screenFile; message = "Audio mux failed; video only" }
                } else { video = screenFile; message = "Video saved without audio" }
            }
            val last = state.value
            val report = diagnostic.report(Build.MODEL, Build.VERSION.SDK_INT, source, model, gain, rate, last.seconds, message, internal != null, last.micStatus)
            main.post {
                worker = null
                state.value = last.copy(active = false, finalizing = false, paused = false, screenReady = false, message = message,
                    raw = if (saved) raw else null, treated = if (saved) treated else null, internal = internal, video = video, micMuted = false, report = report,
                    playbackStatus = if (playbackEnabled && data != null && internal == null) "Unavailable or no data" else playbackStatus)
                stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
            }
        }
    }
    override fun onDestroy() { running.set(false); overlay?.close(); overlay = null; super.onDestroy() }
}
