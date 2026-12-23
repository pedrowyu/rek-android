package com.poise.android.rek

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadataRetriever
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.audio.CustomAudioEffect
import kotlinx.coroutines.flow.update
import com.pedro.library.rtmp.RtmpDisplay
import com.poise.android.R
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.util.Locale

internal data class LiveStatus(val phase: String = "idle", val host: String? = null,
    val bitrate: Long = 0, val startedAt: Long = 0L, val localCopy: Boolean = false,
    val message: String? = null, val audio: String = "mic", val gain: Float = 1f,
    val muted: Boolean = false, val peakDb: Float? = null,
    val voiceGain: Float = 1f, val gameGain: Float = .65f, val voiceMuted: Boolean = false,
    val gameMuted: Boolean = false, val voicePeakDb: Float? = null, val gamePeakDb: Float? = null,
    val micIssue: String? = null, val aiModel: String = "Off", val clipping: Boolean = false) {
    val busy get() = phase in listOf("starting", "connecting", "live", "stopping")
}

/** Separate foreground session: one MediaProjection and one encoded master mix.
 * The established multitrack recorder is not started alongside this pipeline. */
class RekLiveService : Service() {
    companion object {
        const val START = "com.rek.live.START"
        const val STOP = "com.rek.live.STOP"
        private const val CHANNEL = "rek_live"
        private const val NOTIFICATION = 2303
        internal val state = MutableStateFlow(LiveStatus())
        internal fun setGain(value: Float) { state.update { if (it.busy) it.copy(gain = value.coerceIn(0f, 1.5f)) else it } }
        internal fun setMuted(muted: Boolean) { state.update { if (it.busy) it.copy(muted = muted, peakDb = if (muted) null else it.peakDb) else it } }
        internal fun setChannelGain(voice: Boolean, value: Float) {
            state.update { if (!it.busy) it else if (voice) it.copy(voiceGain = value.coerceIn(0f, 1.5f))
                else it.copy(gameGain = value.coerceIn(0f, 1.5f)) }
        }
        internal fun setChannelMute(voice: Boolean, muted: Boolean) {
            state.update { if (!it.busy) it else if (voice) it.copy(voiceMuted = muted, voicePeakDb = if (muted) null else it.voicePeakDb)
                else it.copy(gameMuted = muted, gamePeakDb = if (muted) null else it.gamePeakDb) }
        }
    }
    private val handler = Handler(Looper.getMainLooper())
    private var stream: RtmpDisplay? = null
    private var localFile: File? = null
    private var voiceInput: LiveVoiceInput? = null
    private var directVoice: LiveVoiceProcessor? = null
    private var generation = 0
    private var finishing = false
    private val pt get() = Locale.getDefault().language == "pt"
    private fun t(a: String, b: String) = if (pt) a else b

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            finish(null)
            return START_NOT_STICKY
        }
        if (intent?.action != START) {
            if (stream == null) stopSelf()
            return START_NOT_STICKY
        }
        if (stream != null || finishing) return START_NOT_STICKY
        if (MicService.state.value.active || MicService.state.value.finalizing) {
            state.value = LiveStatus("error", message = "recorder_busy")
            stopSelf()
            return START_NOT_STICKY
        }
        val dest = LiveDestination.parse(intent.getStringExtra("endpoint").orEmpty(), intent.getStringExtra("key").orEmpty())
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>("projection")
        if (dest == null || data == null) {
            state.value = LiveStatus("error", message = "invalid")
            stopSelf()
            return START_NOT_STICKY
        }
        val audio = intent.getStringExtra("audio")?.takeIf { it in setOf("mic", "device", "mix") } ?: "mic"
        val model = intent.getStringExtra("model")?.takeIf { it in setOf("Off", "DF3", "GTCRN") } ?: "Off"
        val source = intent.getStringExtra("micSource") ?: "MIC"
        val micGain = intent.getFloatExtra("micGain", 12f).coerceIn(0f, 30f)
        val agc = intent.getBooleanExtra("agc", true)
        val gate = intent.getStringExtra("gate") ?: "STANDARD"
        val strength = intent.getFloatExtra("denoiseIntensity", 100f)
        val voiceGain = intent.getFloatExtra("voiceMix", 1f).coerceIn(0f, 1.5f)
        val gameGain = intent.getFloatExtra("gameMix", .65f).coerceIn(0f, 1.5f)
        val master = intent.getFloatExtra("masterMix", 1f).coerceIn(0f, 1.5f)
        val copy = intent.getBooleanExtra("copy", false)
        val size = intent.getIntExtra("resolution", 720).takeIf { it in listOf(480, 720, 1080) } ?: 720
        val rate = intent.getIntExtra("bitrate", 4).coerceIn(2, 8)
        // Remove credentials from the retained intent as soon as they are parsed.
        intent.removeExtra("key")
        intent.removeExtra("endpoint")
        state.value = LiveStatus("starting", host = dest.host, audio = audio, gain = master,
            voiceGain = voiceGain, gameGain = gameGain, aiModel = if (audio == "device") "Off" else model)
        try {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "REK Live", NotificationManager.IMPORTANCE_LOW))
            val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                if (audio != "device") ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            startForeground(NOTIFICATION, notification(), type)
            val id = ++generation
            val checker = object : ConnectChecker {
                private fun post(work: () -> Unit) {
                    handler.post { if (generation == id && !finishing && stream != null) work() }
                }
                override fun onConnectionStarted(url: String) = post {
                    state.update { it.copy(phase = "connecting") }
                    refresh()
                }
                override fun onConnectionSuccess() = post {
                    state.update { it.copy(phase = "live", startedAt = SystemClock.elapsedRealtime()) }
                    refresh()
                }
                override fun onConnectionFailed(reason: String) = post { finish("connection") }
                override fun onNewBitrate(bitrate: Long) = post { state.update { it.copy(bitrate = bitrate.coerceAtLeast(0)) } }
                override fun onDisconnect() = post { finish("disconnected") }
                override fun onAuthError() = post { finish("auth") }
                override fun onAuthSuccess() = Unit
            }
            val display = RtmpDisplay(this, true, checker)
            stream = display
            display.getStreamClient().setLogs(false)
            display.getStreamClient().setReTries(0)
            if (dest.secure) display.getStreamClient().addCertificates(arrayOf(LiveTlsTrust(dest.host)))
            display.setIntentResult(Activity.RESULT_OK, data)
            display.setMediaProjectionCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    handler.post { if (generation == id && !finishing) finish("projection") }
                }
            })
            @Suppress("DEPRECATION")
            val metrics = DisplayMetrics().also { getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(it) }
            val (w, h) = VideoResolution.dimensions(metrics.widthPixels, metrics.heightPixels, size)
            check(display.prepareVideo(w, h, 30, rate * 1_000_000, 0, metrics.densityDpi))
            val ring = LiveVoiceRing()
            val processor = if (audio == "device") null else LiveVoiceProcessor(this, model, micGain, agc, gate, strength)
            if (audio == "mix") {
                val input = LiveVoiceInput(checkNotNull(processor), source, ring) { issue ->
                    state.update { if (it.busy && it.audio == "mix") it.copy(micIssue = issue) else it }
                }
                voiceInput = input
                input.start()
            } else directVoice = processor
            display.setAudioMaxInputSize(if (audio == "mic") checkNotNull(processor).directSamples * 2 else 1920)
            val prepared = if (audio != "mic") display.prepareInternalAudio(128_000, 48000, true)
                else display.prepareAudio(MicCapture.sourceId(source), 128_000, 48000, false, false, false)
            check(prepared)
            display.setCustomAudioEffect(object : CustomAudioEffect() {
                private var lastMeter = 0L
                override fun process(pcmBuffer: ByteArray): ByteArray {
                    val settings = state.value
                    val levels = if (audio == "mic") {
                        LiveAudioMix.mono(pcmBuffer, checkNotNull(processor).direct(pcmBuffer),
                            settings.voiceGain, settings.voiceMuted, settings.gain, settings.muted)
                    } else {
                        val voice = if (audio == "mix") ring.take(pcmBuffer.size / 4) else null
                        LiveAudioMix.mix(pcmBuffer, voice, settings.voiceGain, settings.voiceMuted,
                            settings.gameGain, settings.gameMuted, settings.gain, settings.muted)
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastMeter >= 100) {
                        lastMeter = now
                        state.update { if (it.busy) it.copy(
                            peakDb = if (it.muted) null else levels.master,
                            voicePeakDb = if (it.voiceMuted) null else levels.voice,
                            gamePeakDb = if (it.gameMuted) null else levels.game,
                            clipping = levels.clipped && !it.muted) else it }
                    }
                    return pcmBuffer
                }
            })
            state.update { it.copy(phase = "connecting") }
            display.startStream(dest.publishUrl())
            if (copy) {
                val dir = RecordingTracksStore.dir(this)
                val file = File(dir, System.currentTimeMillis().toString() + "_rek.mp4")
                localFile = file
                display.startRecord(file.absolutePath)
                state.update { it.copy(localCopy = true) }
            }
            refresh()
            handler.postDelayed({
                if (generation == id && state.value.phase == "connecting") finish("timeout")
            }, 35_000)
        } catch (_: Exception) {
            finish("setup")
        } catch (_: LinkageError) {
            finish("setup")
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val s = state.value
        val stop = PendingIntent.getService(this, 2304, Intent(this, RekLiveService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 2305, Intent(this, RekActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_wave)
            .setContentTitle("REK Live")
            .setContentText(if (s.phase == "live") t("Transmitindo ao vivo", "Broadcasting live") else t("Conectando…", "Connecting…"))
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .addAction(0, t("Encerrar", "End"), stop).build()
    }

    private fun refresh() = getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification())

    private fun finish(error: String?) {
        if (finishing) return
        finishing = true
        generation++
        val s = state.value
        state.value = s.copy(phase = "stopping")
        val display = stream
        stream = null
        runCatching { if (display?.isRecording() == true) display.stopRecord() }
        runCatching { display?.stopStream() }
        voiceInput?.stop()
        voiceInput = null
        runCatching { directVoice?.close() }
        directVoice = null
        val file = localFile
        localFile = null
        val valid = file?.let { f ->
            runCatching {
                val reader = MediaMetadataRetriever()
                try {
                    reader.setDataSource(f.absolutePath)
                    (reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) > 0
                } finally { reader.release() }
            }.getOrDefault(false)
        } ?: false
        if (!valid) file?.delete()
        state.value = LiveStatus(if (error == null) "idle" else "error", message = error ?: if (valid) "saved" else null)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (stream != null && !finishing) finish("disconnected")
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
