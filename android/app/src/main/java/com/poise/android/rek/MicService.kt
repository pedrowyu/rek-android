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
import kotlinx.coroutines.flow.StateFlow

data class ProbeState(
    val active: Boolean = false, val inputDb: Float = -120f, val outputDb: Float = -120f,
    val route: String = "-", val silenced: Boolean? = null, val seconds: Long = 0,
    val message: String = "Idle", val raw: File? = null, val treated: File? = null,
    val video: File? = null, val internal: File? = null, val audioMode: String = "-",
    val playbackStatus: String = "-", val playbackDb: Float? = null,
    val micStatus: String = "-", val paused: Boolean = false, val screenReady: Boolean = false,
    val finalizing: Boolean = false, val micMuted: Boolean = false, val report: String? = null,
    val micSource: String = "-", val micRestarts: Int = 0, val inCall: Boolean = false,
    val accessibility: Boolean = false, val micPaddedMs: Long = 0, val hasMic: Boolean = false,
    val hasPlayback: Boolean = false, val galleryUri: String? = null, val galleryStatus: String? = null,
    val guardYields: Int = 0, val callBlocked: Boolean = false,
    val shizuku: String? = null, val saveProgress: Float? = null,
    /**
     * Beta 22 mixer: true peak of each track in the last mixer-levels window (~50 ms, see
     * [MicService.mixerLevels]); the 250 ms state tick reuses that window, it does not reset
     * peaks itself. [playbackPeakDb] is the game channel when split, the combined
     * game+call channel when not. [callPeakDb] is only set when [splitInternal] — there is
     * no fake call channel in combined mode. [internalMuted] mutes game/combined,
     * [callMuted] mutes the split call channel.
     */
    val voicePeakDb: Float? = null, val playbackPeakDb: Float? = null, val internalMuted: Boolean = false,
    val splitInternal: Boolean = false, val callPeakDb: Float? = null,
    val gamePeakDb: Float? = null, val callMuted: Boolean = false,
    /** Current "follow phone media volume" gain for the game/combined channel (1 = unchanged). */
    val mediaGain: Float = 1f, val followMediaVolume: Boolean = false,
    val callGain: Float = 1f, val controlMode: String = "MIX"
)

/**
 * Fast mixer levels for the bars: published by MicService every ~50 ms while recording
 * (peaks read + reset on that tick), so the UI can animate smoothly instead of stepping
 * at the 250 ms ProbeState rate. [callPeakDb] is null unless the recording split call and
 * game; [gamePeakDb] is then the game channel, otherwise the combined game+call channel
 * (or the PlaybackCapture game channel without Shizuku). Null means no peak above the
 * floor in the window (silence, pause or no such channel).
 */
data class MixerLevels(
    val voicePeakDb: Float?, val callPeakDb: Float?, val gamePeakDb: Float?, val atMs: Long,
    val mediaGain: Float = 1f
)

class MicService : Service() {
    companion object {
        const val START = "rek.mic.START"
        const val STOP = "rek.mic.STOP"
        const val PAUSE = "rek.mic.PAUSE"
        const val MUTE = "rek.mic.MUTE"
        const val PANEL = "rek.mic.PANEL"
        const val CHANNEL = "rek_recording"
        /** Safety cap (Beta 17 removed the 10-minute beta limit). Recording also stops when storage runs low. */
        const val LIMIT_MS = 3 * 3_600_000L
        const val MIN_FREE_BYTES = 500L * 1024 * 1024
        val state = MutableStateFlow(ProbeState())
        private val _mixerLevels = MutableStateFlow(MixerLevels(null, null, null, 0L))
        /** Mixer bar levels at ~50 ms while recording; see [MixerLevels]. */
        val mixerLevels: StateFlow<MixerLevels> = _mixerLevels
        /** Adjustable while recording: sensitivity applies live, levels apply when the MP4 is mixed. */
        @Volatile var liveGain = 12f
        @Volatile var voiceLevel = 1f
        @Volatile var gameLevel = 0.65f
        @Volatile var masterLevel = 1f
        /** Voice priority: dB the game/call track is lowered while the user talks (applied at mix). */
        @Volatile var duckDb = 6f
        @Volatile var autoBalance = true
        /**
         * Beta 22 mixer mutes. Each toggle is timestamped on the recording timeline
         * (MuteTracker) and the final mix silences exactly the muted stretches; before
         * this fix only the mute state at finalize time counted, so muting mid-recording
         * and unmuting before stopping left the whole track audible ("mute não pega").
         * Muting never changes what the user hears live or what friends hear in the call;
         * it only silences that channel in the recording.
         */
        @Volatile var internalMuted = false
        /** Split call channel level (friends' voices); only used when splitInternal. */
        @Volatile var callLevel = 0.65f
        @Volatile var callMuted = false
        /**
         * "Follow phone media volume": playback capture is pre-output-volume, so MicService
         * polls STREAM_MUSIC while recording and records relative gain points (reference =
         * volume at recording start). Applied to game/combined at mix/remix; split call is
         * never touched. Zero/muted phone media => gain 0 in that stretch.
         */
        @Volatile var followMediaVolume = false
        @Volatile var currentMediaGain = 1f
        /** Call-volume follow (STREAM_VOICE_CALL) for the split call channel. */
        @Volatile var followCallVolume = false
        @Volatile var currentCallGain = 1f
        /** BASIC (phone volumes only), MIX (mixer only) or ADVANCED (both). */
        @Volatile var controlMode = "MIX"
        @Volatile var gateMode = "STANDARD" // beta6 precision gate intensity
        @Volatile var denoiseIntensity = 100f // beta7: 0-100% reduction (100 = pure model)
        @Volatile var monitorEnabled = false // beta7: hear own processed voice
        @Volatile var monitorVolume = 0.5f
        @Volatile var maxMediaFraction = 0f // highest media volume fraction seen (bleed risk)
        @Volatile var echoReduce = false // AEC default off: beta2 AEC broke DF3/GTCRN denoise on A54
        @Volatile var micNoFx = false // beta15 experimental worsened call; off by default beta16
        /** Beta16: AUTO dual mic (solo outside call, pinned beta10 mic in call), SOLO beta9, CALL beta10. */
        @Volatile var micPriority = "AUTO"
        @Volatile var voiceTrackLabel = "solo"
        private val gainTracker = GainTracker()
        private val callGainTracker = GainTracker()
        private val muteLock = Any()
        private val voiceMuteTracker = MuteTracker()
        private val gameMuteTracker = MuteTracker()
        private val callMuteTracker = MuteTracker()
        @Volatile private var timelineOriginNs = 0L
        @Volatile private var pausedAccumMs = 0L
        @Volatile private var pauseStartMs = 0L
        @Volatile private var acceptingMuteEvents = false
        /** Current media output type for the volume dB curve (headphones before speaker). */
        fun mediaOutputType(manager: AudioManager): Int {
            val types = runCatching {
                manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }.toSet()
            }.getOrDefault(emptySet())
            return listOf(AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_USB_HEADSET).firstOrNull { it in types }
                ?: AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        }
        /** Current position on the final-video timeline, in microseconds (pauses excluded). */
        fun timelineUs(): Long {
            val origin = timelineOriginNs
            if (origin <= 0L) return 0L
            val nowMs = SystemClock.elapsedRealtime()
            val pausedNow = if (pauseStartMs > 0L) nowMs - pauseStartMs else 0L
            val ms = nowMs - origin / 1_000_000L - pausedAccumMs - pausedNow
            return ms.coerceAtLeast(0L) * 1000L
        }
        fun resetMuteAutomation() = synchronized(muteLock) {
            voiceMuteTracker.reset(); gameMuteTracker.reset(); callMuteTracker.reset()
            gainTracker.reset(); callGainTracker.reset(); currentMediaGain = 1f; currentCallGain = 1f
            timelineOriginNs = 0L; pausedAccumMs = 0L; pauseStartMs = 0L
            acceptingMuteEvents = true
        }
        fun setTimelineOrigin(startedNs: Long) { timelineOriginNs = startedNs }
        fun notePause(paused: Boolean) {
            val nowMs = SystemClock.elapsedRealtime()
            if (paused) { if (pauseStartMs == 0L) pauseStartMs = nowMs }
            else if (pauseStartMs > 0L) { pausedAccumMs += nowMs - pauseStartMs; pauseStartMs = 0L }
        }
        fun setVoiceMuted(muted: Boolean) = synchronized(muteLock) {
            if (acceptingMuteEvents) voiceMuteTracker.set(muted, timelineUs())
        }
        /** Toggles the game/combined mute and timestamps it; returns the new state. */
        fun toggleInternalMute(): Boolean = synchronized(muteLock) {
            internalMuted = !internalMuted
            if (acceptingMuteEvents) gameMuteTracker.set(internalMuted, timelineUs())
            internalMuted
        }
        /** Toggles the split call mute and timestamps it; returns the new state. */
        fun toggleCallMute(): Boolean = synchronized(muteLock) {
            callMuted = !callMuted
            if (acceptingMuteEvents) callMuteTracker.set(callMuted, timelineUs())
            callMuted
        }
        /** Records one media-volume gain point on the recording timeline. */
        fun noteMediaGain(gain: Float) = synchronized(muteLock) {
            currentMediaGain = gain.coerceIn(0f, 1f)
            if (acceptingMuteEvents) gainTracker.set(currentMediaGain, timelineUs())
        }
        fun finishGainAutomation(): List<GainPoint> = synchronized(muteLock) { gainTracker.finish() }
        fun noteCallGain(gain: Float) = synchronized(muteLock) {
            currentCallGain = gain.coerceIn(0f, 1f)
            if (acceptingMuteEvents) callGainTracker.set(currentCallGain, timelineUs())
        }
        fun finishCallGainAutomation(): List<GainPoint> = synchronized(muteLock) { callGainTracker.finish() }
        /** Closes open mute stretches at the recording end; later toggles no longer count. */
        fun finishMuteAutomation(): Triple<List<MuteInterval>, List<MuteInterval>, List<MuteInterval>> =
            synchronized(muteLock) {
                acceptingMuteEvents = false
                val endUs = timelineUs()
                Triple(voiceMuteTracker.finish(endUs), gameMuteTracker.finish(endUs),
                    callMuteTracker.finish(endUs))
            }
    }
    private val running = AtomicBoolean(false)
    private val pauseWanted = AtomicBoolean(false)
    private val muteWanted = AtomicBoolean(false)
    private var hasMic = false
    private var hasScreen = false
    private var worker: Thread? = null
    private var overlay: FloatingControls? = null
    @Volatile private var hybridControlsVisible = false
    private var lastNotified: Triple<Boolean, Boolean, Boolean>? = null
    private var panelOpen = false
    private var floatingHiddenWanted = false
    @Volatile private var shellLink: IRekShell? = null
    private var shizukuNote = "Shizuku: not requested"
    private val main = Handler(Looper.getMainLooper())
    override fun onBind(intent: Intent?) = null
    private fun togglePause() {
        if (running.get() && state.value.screenReady) pauseWanted.set(!pauseWanted.get())
    }
    private fun toggleMute() {
        if (!running.get() || !hasMic) return
        val muted = !muteWanted.get(); muteWanted.set(muted)
        setVoiceMuted(muted)
        runCatching { shellLink?.setMicMuted(muted) }
        state.value = state.value.copy(micMuted = muted)
        refreshNotification(state.value, force = true)
        overlay?.render(state.value)
    }
    private fun refreshNotification(s: ProbeState, force: Boolean = false) {
        panelOpen = overlay?.isPanelOpen() ?: panelOpen
        val key = Triple(s.paused, muteWanted.get(), panelOpen)
        if (!force && key == lastNotified) return
        lastNotified = key
        runCatching { getSystemService(NotificationManager::class.java).notify(2301, notification(s.paused, hasScreen, s.seconds)) }
    }
    private fun notification(paused: Boolean, screen: Boolean, seconds: Long = 0): Notification {
        fun action(code: Int, name: String) = PendingIntent.getService(this, code,
            Intent(this, MicService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 3, Intent(this, RekActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_wave)
            .setContentTitle("REK • " + if (paused) "Pausado / Paused" else "Gravando / Recording")
            .setOngoing(true).setContentIntent(open).setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(R.drawable.ic_stop, "Parar / Stop", action(1, STOP))
        if (!paused) builder.setUsesChronometer(true).setShowWhen(true).setWhen(System.currentTimeMillis() - seconds * 1000)
        else builder.setContentText("%d:%02d".format(seconds / 60, seconds % 60))
        if (screen) builder.addAction(R.drawable.ic_wave, if (paused) "Continuar / Resume" else "Pausar / Pause", action(2, PAUSE))
        // Pedro (2026-12-17): Parar, Pausar and Abrir/Fechar painel on the notification,
        // usable with a game in front. Android shows at most 3 actions, so the panel
        // toggle takes the old voice-mute slot (voice mute stays on the panel/mixer).
        builder.addAction(R.drawable.ic_wave,
            if (panelOpen) "Fechar painel / Close panel" else "Abrir painel / Open panel", action(5, PANEL))
        return builder.build()
    }
    /** Notification Abrir/Fechar painel: shows/hides the floating strip without
     *  touching the recording. Creates the overlay on demand if it was not started
     *  with the recording (and overlay permission exists). */
    private fun togglePanel() {
        if (!running.get()) return
        main.post {
            var created = false
            if (overlay == null) {
                val a11y = RekControlAccessibilityService.instance
                if (a11y != null || Settings.canDrawOverlays(this)) {
                    overlay = FloatingControls(a11y ?: this, a11y != null, ::togglePause,
                        { running.set(false) }, if (hasMic) ::toggleMute else null, hasScreen,
                        floatingHiddenWanted)
                    runCatching { overlay?.show() }.onFailure { overlay = null }
                    created = overlay != null
                }
            }
            // Just created for "Abrir painel": open it, don't toggle it straight shut.
            panelOpen = when {
                overlay == null -> false
                created && overlay!!.isPanelOpen() -> true
                else -> overlay!!.togglePanelFromNotification()
            }
            refreshNotification(state.value, force = true)
            overlay?.render(state.value)
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { running.set(false); return START_NOT_STICKY }
        if (intent?.action == PAUSE) { togglePause(); refreshNotification(state.value, force = true); return START_NOT_STICKY }
        if (intent?.action == MUTE) { toggleMute(); return START_NOT_STICKY }
        if (intent?.action == PANEL) { togglePanel(); return START_NOT_STICKY }
        if (intent?.action != START || worker != null || !running.compareAndSet(false, true)) return START_NOT_STICKY
        @Suppress("DEPRECATION")
        val data = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("projection", Intent::class.java) else intent.getParcelableExtra<Intent>("projection")
        val mic = intent.getBooleanExtra("micEnabled", true) || data == null
        val playback = intent.getBooleanExtra("playbackEnabled", true)
        val gain = intent.getFloatExtra("gain", 12f)
        val agc = intent.getBooleanExtra("agc", true)
        val model = intent.getStringExtra("model") ?: "Off"
        val source = intent.getStringExtra("source")?.takeIf { it in MicSources.ALL } ?: "MIC"
        val orientation = VideoResolution.recordingFormat(intent.getStringExtra("videoOrientation"), intent.getBooleanExtra("autoRotate", true))
        val settings = VideoSettings(intent.getIntExtra("resolution", 1080), intent.getIntExtra("fps", 30), intent.getIntExtra("bitrate", 8), intent.getStringExtra("codec") ?: "H264", orientation == "AUTO", orientation)
        voiceLevel = intent.getFloatExtra("voiceMix", 1f)
        gameLevel = intent.getFloatExtra("gameMix", 0.65f)
        callLevel = intent.getFloatExtra("callMix", gameLevel)
        masterLevel = intent.getFloatExtra("masterMix", 1f)
        duckDb = intent.getFloatExtra("duck", 6f)
        autoBalance = intent.getBooleanExtra("autoBalance", true)
        echoReduce = intent.getBooleanExtra("echoReduce", false)
        micNoFx = intent.getBooleanExtra("micNoFx", false)
        micPriority = "AUTO" // Smart Mic replaces legacy manual choices
        gateMode = intent.getStringExtra("gateMode") ?: "STANDARD"
        denoiseIntensity = intent.getFloatExtra("denoiseIntensity", 100f).coerceIn(0f, 100f)
        monitorEnabled = intent.getBooleanExtra("monitorEnabled", false)
        monitorVolume = intent.getFloatExtra("monitorVolume", 0.5f).coerceIn(0f, 1f)
        maxMediaFraction = 0f
        controlMode = intent.getStringExtra("controlMode") ?: if (intent.getBooleanExtra("followMediaVolume", false)) "ADVANCED" else "MIX"
        followMediaVolume = controlMode != "MIX"
        followCallVolume = controlMode != "MIX"
        internalMuted = false
        callMuted = false
        resetMuteAutomation()
        _mixerLevels.value = MixerLevels(null, null, null, 0L)
        liveGain = gain
        val autoGallery = intent.getBooleanExtra("autoGallery", true)
        val useShizuku = intent.getBooleanExtra("shizuku", false) && data != null
        val hybridRequested = intent.getBooleanExtra("hybridMic", false)
        hybridControlsVisible = false
        shizukuNote = "Shizuku: wanted=${intent.getBooleanExtra("shizukuWanted", false)}, status=${intent.getStringExtra("shizukuStatus") ?: "?"}, connectionRequested=$useShizuku"
        if (useShizuku) ShizukuBridge.bind()
        pauseWanted.set(false); muteWanted.set(false); hasMic = mic; hasScreen = data != null; lastNotified = null
        panelOpen = false; floatingHiddenWanted = intent.getBooleanExtra("floatingHidden", false)
        state.value = ProbeState(active = true, message = "Starting", hasMic = mic, hasPlayback = playback && data != null)
        try {
            getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "REK recording", NotificationManager.IMPORTANCE_LOW))
            var type = if (data != null) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
            if (mic) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (Build.VERSION.SDK_INT >= 30) startForeground(2301, notification(false, data != null), type)
            else startForeground(2301, notification(false, data != null))
            val a11y = RekControlAccessibilityService.instance
            if (intent.getBooleanExtra("floating", false) && (a11y != null || Settings.canDrawOverlays(this))) {
                overlay = FloatingControls(a11y ?: this, a11y != null, ::togglePause, { running.set(false) }, if (mic) ::toggleMute else null, data != null,
                    intent.getBooleanExtra("floatingHidden", false))
                runCatching { overlay?.show() }.onFailure { overlay = null }
                panelOpen = overlay?.isPanelOpen() ?: false
                hybridControlsVisible = overlay?.isVisibleAccessibilityControls() == true
                main.post { hybridControlsVisible = overlay?.isVisibleAccessibilityControls() == true }
                refreshNotification(state.value, force = true)
            }
        } catch (e: Exception) {
            running.set(false); state.value = ProbeState(message = "Start failed: " + e.javaClass.simpleName); stopSelf(); return START_NOT_STICKY
        }
        worker = Thread({ capture(data, mic, playback, source, model, gain, agc, settings, autoGallery, useShizuku, hybridRequested) }, "REK capture").also {
            it.priority = Thread.MAX_PRIORITY; it.start()
        }
        return START_NOT_STICKY
    }

    private fun modeName(mode: Int) = when (mode) {
        AudioManager.MODE_IN_COMMUNICATION -> "IN_COMMUNICATION"; AudioManager.MODE_IN_CALL -> "IN_CALL"
        AudioManager.MODE_NORMAL -> "NORMAL"; AudioManager.MODE_RINGTONE -> "RINGTONE"
        else -> mode.toString()
    }

    private fun capture(data: Intent?, micEnabled: Boolean, playbackEnabled: Boolean, preferredSource: String, model: String,
                        gain: Float, agc: Boolean, settings: VideoSettings, autoGallery: Boolean, useShizuku: Boolean, hybridRequested: Boolean) {
        var projection: MediaProjection? = null
        var screen: ScreenCapture? = null
        var playback: PlaybackCapture? = null
        var mic: MicCapture? = null
        var denoiser: Denoiser? = null
        var monitor: VoiceMonitor? = null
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
        val unprocessed = manager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val recovery = MicRecovery(MicSources.chain(preferredSource, unprocessed), callChain = MicSources.callChain(unprocessed,
            getSharedPreferences("rek_runtime", MODE_PRIVATE).getString("callSource", null)))
        var aligner: TimelineAligner? = null
        var micStartMs = 0L
        var micPausedMs = 0L
        var reopenAt = -1L
        val guard = MicCoexistenceGuard(allowConcurrent=RekControlAccessibilityService.instance!=null)
        var hybridActive = false
        var hybridGuardReason = ""
        fun selectedInput() = if (hybridActive) "VOICE_RECOGNITION" else safeCaptureName(recovery.source)
        fun hybridControlsAuthorized() = RekControlAccessibilityService.instance != null && hybridControlsVisible
        val appSmartMode=SmartMicMode()
        val smartCommunication=AtomicBoolean(false)
        var previousSmartMode:Boolean?=null
        var guardPermits=true
        var externalMicActive=false
        var nextGuardPoll=0L
        var shellProtected=false
        var shellYields=0
        var shellPadMs=0L
        var shellSilenced:Boolean?=null
        var shellRoute:Int?=null
        var shellGuardReason=""
        var lastTick = 0L
        var tickRead = 0L
        var tickNonZero = 0L
        var segKey = ""
        var segStart = 0L
        var segRead = 0L
        var segNonZero = 0L
        var segSilenced = 0
        var segTicks = 0
        fun flushSegment(now: Long) {
            if (segKey.isEmpty() || now <= segStart) return
            val secs = (now - segStart) / 1000.0
            val delivered = if (secs > 0) 100.0 * segRead / (rate * secs) else 0.0
            val nonZero = if (segRead > 0) 100.0 * segNonZero / segRead else 0.0
            diagnostic.segment("$segKey | %.1f s | %.0f%% | %.0f%% | $segSilenced/$segTicks".format(java.util.Locale.US, secs, delivered, nonZero))
        }
        var galleryUri: String? = null
        var galleryStatus: String? = null
        // Shizuku (shell) capture: mic in parallel with the app mic, plus call+game+media playback.
        var shell: IRekShell? = null
        var shellMicFile: File? = null
        /** Stream 1 file: call-only when split, combined call+game+media otherwise. */
        var shellCallFile: File? = null
        /** Stream 2 file: game/media only, kept only when the shell split the channels. */
        var shellGameFile: File? = null
        var shellSplit = false
        var shellMicStartNs = 0L
        var shellCallStartNs = 0L
        var shellGameStartNs = 0L
        var shellLabel: String? = null
        var shellMicDb = -120f
        var shellCallDb: Float? = null
        var shellGameDb: Float? = null
        val pullRunning = AtomicBoolean(false)
        // Live levels for automatic balance (no extra pass over the files when saving).
        // callLevelTracker measures stream 1 (call when split, combined otherwise);
        // gameLevelTracker measures stream 2 (game, split only).
        val voiceLevelTracker = LevelTracker(48000)
        val callLevelTracker = LevelTracker(48000)
        val gameLevelTracker = LevelTracker(48000)
        var liveTreatedFile: File? = null
        var shellOutDb = -120f
        // Beta 22 mixer peaks: highest true peak since the last ~50 ms mixer-levels tick
        // (read + reset there; the 250 ms ProbeState tick only reuses the published window).
        val shellVoicePeakDb = java.util.concurrent.atomic.AtomicReference(-120f)
        val shellCallPeakDb = java.util.concurrent.atomic.AtomicReference(-120f)
        val shellGamePeakDb = java.util.concurrent.atomic.AtomicReference(-120f)
        var appVoicePeakDb = -120f
        var shellStats = ""
        var puller: Thread? = null
        var pullError: String? = null
        fun kv(text: String) = text.split(';').mapNotNull { part -> part.indexOf('=').takeIf { it > 0 }?.let { part.substring(0, it) to part.substring(it + 1) } }.toMap()
        val a11yAtStart = RekControlAccessibilityService.isEnabled(this)
        diagnostic.note(shizukuNote)
        diagnostic.note("Smart Mic: AUTO (all visible microphone sessions; no app allowlist)")
        diagnostic.note("Video orientation: ${settings.orientation}")
        diagnostic.note("Hybrid Mic: requested=$hybridRequested")
        diagnostic.note("App version: " + runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty())
        diagnostic.note("Accessibility service enabled at start: $a11yAtStart")
        diagnostic.note("UNPROCESSED supported: $unprocessed | Source chain: " + MicSources.chain(preferredSource, unprocessed).joinToString(" > "))
        try {
            if (micEnabled) {
                denoiser = try { when (model) { "DF3" -> DF3Processor(this); "GTCRN" -> GTCRNProcessor(this); else -> null } }
                catch (_: Exception) { micStatus = "AI unavailable; raw gain only"; null }
                catch (_: LinkageError) { micStatus = "AI unavailable; raw gain only"; null }
                // Align the GTCRN bypass VAD with the silence gate, so quiet speech
                // between -50 and -40 dBFS is cleaned instead of bypassed at -20 dB.
                denoiser?.silenceThresholdDb = -50f
                denoiser?.residualGain = (100f - denoiseIntensity) / 100f
                rate = denoiser?.sampleRate ?: 48000
                frameSize = denoiser?.frameSize ?: 480
                delay = denoiser?.delaySamples ?: 0
            }
            monitor = if (monitorEnabled) runCatching { VoiceMonitor(this, rate) }.getOrNull() else null
            if (data != null) {
                val mp = getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, data)
                projection = mp
                mp.registerCallback(object : MediaProjection.Callback() { override fun onStop() { running.set(false) } }, main)
                // Bind before starting the video so a slow shell process does not create
                // a silent opening in the recording. READY means permission, not a live service.
                val sh = if (useShizuku) ShizukuBridge.await(12000) else null
                if (useShizuku) {
                    diagnostic.note("Shizuku connection: ${ShizukuBridge.connectionDetail}; uid=${ShizukuBridge.uid()}; connected=${sh != null}")
                    if (sh == null) {
                        shellLabel = "unavailable"
                        diagnostic.note("Shizuku: service not connected (status ${ShizukuBridge.status.value}); normal mode")
                    }
                }
                hybridActive = HybridMicPolicy.select(hybridRequested, micEnabled, playbackEnabled, sh != null,
                    RekControlAccessibilityService.instance != null, hybridControlsVisible)
                if (hybridRequested) diagnostic.note("Hybrid Mic: active=$hybridActive; connected=${RekControlAccessibilityService.instance != null}; visibleControls=$hybridControlsVisible; shizuku=${sh != null}; mic=$micEnabled; playback=$playbackEnabled")
                check(running.get()) { "Recording cancelled before capture" }
                val sc = ScreenCapture(this, mp, File(dir, "${id}_screen.mp4"), settings)
                screen = sc; sc.start(); setTimelineOrigin(sc.startedNs)
                if (useShizuku) {
                    if (sh == null) { shellLabel = "unavailable" }
                    else {
                        val mf = if (micEnabled && !hybridActive) File(dir, "${id}_shell_mic.wav").also { WavFiles.placeholder(it) } else null
                        if (hybridActive) diagnostic.note("Hybrid Mic: Shizuku playback only; app owns the single microphone")
                        val cf = if (playbackEnabled) File(dir, "${id}_shell_call.wav").also { WavFiles.placeholder(it) } else null
                        val gf = if (playbackEnabled) File(dir, "${id}_shell_game.wav").also { WavFiles.placeholder(it) } else null
                        val micModeCode = 5000 // Smart Mic: one unpinned, non-private input
                        val result = try { sh.start(safeCaptureSource(MicCapture.sourceId(preferredSource)) + micModeCode, rate, mf != null, cf != null) }
                            catch (e: Exception) { "ok=0;error=" + e.javaClass.simpleName + ": " + (e.message ?: "").replace(';', ',').replace('=', ':') }
                        diagnostic.note("Shizuku start (uid ${ShizukuBridge.uid()}): $result")
                        val r = kv(result)
                        shellMicStartNs = r["micStartNs"]?.toLongOrNull() ?: 0
                        shellCallStartNs = r["callStartNs"]?.toLongOrNull() ?: 0
                        shellGameStartNs = r["gameStartNs"]?.toLongOrNull() ?: 0
                        // Split is only real with both internal streams running; anything
                        // else is the combined channel on stream 1, exactly as before.
                        shellSplit = r["split"] == "1" && shellCallStartNs > 0 && shellGameStartNs > 0
                        diagnostic.note("Shizuku capture: used=${shellMicStartNs > 0 || shellCallStartNs > 0}; microphone=${shellMicStartNs > 0}; playback=${shellCallStartNs > 0}")
                        if (shellMicStartNs > 0) shellMicFile = mf else mf?.delete()
                        if (shellCallStartNs > 0) shellCallFile = cf else cf?.delete()
                        if (shellSplit) shellGameFile = gf else gf?.delete()
                        if (playbackEnabled && shellCallFile != null) {
                            diagnostic.note(if (shellSplit)
                                "Shizuku split: call (voice communication) and game/media on separate tracks"
                            else "Shizuku combined fallback: call+game+media on one track" +
                                (r["splitError"]?.takeIf { it.isNotBlank() }?.let { " (split: $it)" } ?: ""))
                        }
                        if (shellMicStartNs > 0 || shellCallStartNs > 0) {
                            shell = sh; shellLink = sh
                            val targets = arrayOf(shellMicFile, shellCallFile, shellGameFile)
                            // Beta 17: the Shizuku voice is denoised and levelled while recording (as the app
                            // mic path does), so long recordings finalize quickly instead of re-processing at the end.
                            val treatedTarget = shellMicFile?.let { File(dir, "${id}_treated_shizuku.wav") }
                            liveTreatedFile = treatedTarget
                            val dn = denoiser
                            val fs = frameSize
                            pullRunning.set(true)
                            puller = Thread({
                                val outs = targets.map { f -> f?.let { java.io.FileOutputStream(it, true) } }
                                val writer = treatedTarget?.let { WavWriter(it, rate) }
                                val gainProc = MicGain(liveGain, agc, rate)
                                val gate = dn?.let { SilenceGate(rate) }
                                val precision = PrecisionNoiseGate(rate, GateIntensity.from(gateMode))
                                val dual = false // beta17: dual mic removed; Solo or Call only
                                val am = getSystemService(AudioManager::class.java)
                                var inEnergy = 0.0; var outEnergy = 0.0; var frames = 0L; var active = 0L
                                var wasPinned = false; var switches = 0
                                fun process(srcIn: FloatArray, usePinned: Boolean, n: Int = fs) {
                                    if (usePinned != wasPinned) { switches++; wasPinned = usePinned }
                                    voiceTrackLabel = if (usePinned) "call(compatible)" else "solo"
                                    // Beta10: +8 dB headroom only on pinned track in call.
                                    val inCall = am.mode == AudioManager.MODE_IN_COMMUNICATION || am.mode == AudioManager.MODE_IN_CALL
                                    gainProc.maxDb = liveGain + if (usePinned && inCall) 8f else 0f
                                    val src = if (srcIn.size == fs) srcIn else srcIn.copyOf(fs)
                                    // Raw shell_mic.wav = selected track (Moss cleanup uses it).
                                    outs.getOrNull(0)?.let { o ->
                                        val bb = java.nio.ByteBuffer.allocate(n * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                                        for (k in 0 until n) bb.putShort((src[k].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
                                        o.write(bb.array())
                                    }
                                    dn?.residualGain = (100f - denoiseIntensity) / 100f
                                    val filtered = dn?.processFrame(src) ?: src
                                    precision.intensity = GateIntensity.from(gateMode)
                                    val out = gainProc.process(precision.process(filtered), gate?.update(src))
                                    voiceLevelTracker.add(out, n)
                                    writer?.write(if (n == fs) out else out.copyOf(n))
                                    if (monitorEnabled) monitor?.let { it.volume = monitorVolume; it.write(out, n) }
                                    val ri = AudioMath.rms(src); val ro = AudioMath.rms(out)
                                    inEnergy += ri * ri; outEnergy += ro * ro; frames++
                                    if(!muteWanted.get())diagnostic.observe(AudioMath.db(ri),AudioMath.db(ro),n)
                                    if (AudioMath.db(ri) > -60f) active++
                                    shellOutDb = AudioMath.db(ro)
                                    val pk = AudioMath.db(AudioMath.peak(out.copyOf(n.coerceAtMost(out.size)))); shellVoicePeakDb.updateAndGet { maxOf(it, pk) }
                                }
                                // Dual-track frame queues, aligned by frame index.
                                val soloQ = ArrayDeque<FloatArray>(); val pinQ = ArrayDeque<FloatArray>()
                                var soloPart = FloatArray(fs); var soloPos = 0
                                var pinPart = FloatArray(fs); var pinPos = 0
                                fun feed(bytes: ByteArray, pin: Boolean) {
                                    var i = 0
                                    while (i + 1 < bytes.size) {
                                        val v = ((bytes[i].toInt() and 0xff) or (bytes[i + 1].toInt() shl 8)).toShort() / 32768f
                                        if (pin) { pinPart[pinPos++] = v; if (pinPos == fs) { pinQ.addLast(pinPart); pinPart = FloatArray(fs); pinPos = 0 } }
                                        else { soloPart[soloPos++] = v; if (soloPos == fs) { soloQ.addLast(soloPart); soloPart = FloatArray(fs); soloPos = 0 } }
                                        i += 2
                                    }
                                }
                                fun drainSelected(final: Boolean = false) {
                                    while (soloQ.isNotEmpty()) {
                                        val inCall = am.mode == AudioManager.MODE_IN_COMMUNICATION || am.mode == AudioManager.MODE_IN_CALL
                                        if (dual && pinQ.isEmpty() && !final && soloQ.size <= 100) break // wait pin alignment ~1s max
                                        val solo = soloQ.removeFirst()
                                        val pin = if (pinQ.isNotEmpty()) pinQ.removeFirst() else null
                                        val usePin = when {
                                            smartCommunication.get() -> true // automatic Call gain; no forced route
                                            dual && inCall && pin != null -> true
                                            else -> false
                                        }
                                        process(if (usePin && pin != null) pin else solo, usePin)
                                    }
                                    if (final) { soloQ.clear(); pinQ.clear() }
                                }
                                fun internal(b: ByteArray, tracker: LevelTracker,
                                             peak: java.util.concurrent.atomic.AtomicReference<Float>) {
                                    var k = 0; var pk = 0f
                                    while (k + 1 < b.size) {
                                        val x = ((b[k].toInt() and 0xff) or (b[k + 1].toInt() shl 8)).toShort() / 32768f
                                        tracker.add(x)
                                        val ax = kotlin.math.abs(x); if (ax > pk) pk = ax
                                        k += 2
                                    }
                                    val pdb = AudioMath.db(pk); peak.updateAndGet { maxOf(it, pdb) }
                                }
                                fun pull(): Boolean {
                                    var got = false
                                    // mic streams 0 (solo/pinned) and 3 (dual pinned): selected in drain
                                    if (outs.getOrNull(0) != null) {
                                        val b = sh.read(0, 1 shl 16); if (b.isNotEmpty()) { feed(b, false); got = true }
                                        if (dual) { val b3 = sh.read(3, 1 shl 16); if (b3.isNotEmpty()) { feed(b3, true); got = true } }
                                        drainSelected()
                                    }
                                    for (i in 1..2) {
                                        val o = outs.getOrNull(i) ?: continue
                                        val b = sh.read(i, 1 shl 16); if (b.isNotEmpty()) {
                                            o.write(b); got = true
                                            if (i == 1) internal(b, callLevelTracker, shellCallPeakDb)
                                            else internal(b, gameLevelTracker, shellGamePeakDb)
                                        }
                                    }
                                    return got
                                }
                                try {
                                    while (pullRunning.get()) if (!pull()) Thread.sleep(20)
                                    var guard = 0
                                    while (pull() && guard++ < 4000) Unit
                                    drainSelected(final = true)
                                } catch (e: Exception) { pullError = e.javaClass.simpleName }
                                finally {
                                    outs.forEach { runCatching { it?.close() } }
                                    runCatching { writer?.close() }
                                    if (frames > 0) shellStats = "Shizuku mic RMS in %.1f dBFS, out %.1f dBFS, frames above -60 dBFS %.1f%%, dual=%b switches=%d track=%s".format(java.util.Locale.US,
                                        AudioMath.db(kotlin.math.sqrt(inEnergy / frames).toFloat()), AudioMath.db(kotlin.math.sqrt(outEnergy / frames).toFloat()), 100.0 * active / frames, dual, switches, voiceTrackLabel)
                                }
                            }, "REK shizuku pull").also { it.priority = Thread.MAX_PRIORITY; it.start() }
                        }
                        val why = listOf(r["envError"], r["micError"], r["callError"], r["error"]).firstOrNull { !it.isNullOrBlank() }
                        shellLabel = when {
                            shellSplit && shellMicStartNs > 0 -> "mic + call + game"
                            shellSplit -> "call + game"
                            shellMicStartNs > 0 && shellCallStartNs > 0 -> if (r["voiceComm"] == "true") "mic + call" else "mic + game"
                            shellMicStartNs > 0 -> "mic" + (r["callError"]?.takeIf { it.isNotBlank() }?.let { " (call: ${it.take(110)})" } ?: "")
                            shellCallStartNs > 0 -> "call" + (r["micError"]?.takeIf { it.isNotBlank() }?.let { " (mic: ${it.take(110)})" } ?: "")
                            else -> "failed: " + (why?.take(90) ?: "unknown")
                        }
                    }
                }
                if (playbackEnabled && shellCallFile == null) {
                    playback = runCatching { PlaybackCapture(mp, rate, File(dir, "${id}_internal.wav"), sc.startedNs).also { it.start() } }.getOrNull()
                    playbackStatus = if (playback == null) "Unavailable" else "Capturing permitted media"
                }
            }
            // Beta 15 test: with both mics open, the app mic kept reopening during the call and became
            // Android's "latest" capture, so the Shizuku mic was silenced in 100-600 ms chunks
            // (robotic, cut voice). When the Shizuku mic is running, the app mic stays closed.
            if (micEnabled && shellMicFile != null) {
                micStatus = "Capturing via Shizuku"
                diagnostic.note("App mic not opened: Shizuku mic active")
            } else if (micEnabled) {
                val m = MicCapture(rate, frameSize, echoReduce, micNoFx)
                mic = m
                val snapshot=externalMicrophones(manager,setOfNotNull(playback?.sessionId))
                if(snapshot.telephony)guard.blockUntilIdle("telephone call has priority")
                if(hybridActive && snapshot.active && !HybridMicPolicy.share(hybridControlsAuthorized(), snapshot.telephony, snapshot.others != null))
                    guard.blockUntilIdle("Hybrid: control or recording configuration unavailable")
                guardPermits=guard.mayCapture(SystemClock.elapsedRealtime(),snapshot.others,snapshot.inCall,
                    authorizedVoip=hybridActive && snapshot.communication && hybridControlsAuthorized())
                externalMicActive=snapshot.active
                smartCommunication.set(appSmartMode.observe(SystemClock.elapsedRealtime(),snapshot.activity))
                recovery.setCall(snapshot.active)
                var opened=false
                if(guardPermits) while(!opened) {
                    try { m.open(selectedInput()); opened=true }
                    catch(e:Exception) {
                        diagnostic.note("open ${selectedInput()} failed: ${e.javaClass.simpleName}")
                        if(hybridActive){ guard.blockUntilIdle("Hybrid input open failed"); guardPermits=false; break }
                        if(recovery.onFailure("open failed")==null)break
                    }
                }
                // Keep a silent, aligned voice track even if the game already owns the microphone.
                if(opened||!guardPermits) {
                    micStartMs=SystemClock.elapsedRealtime()
                    micOffset=screen?.let { ((SystemClock.elapsedRealtimeNanos()-it.startedNs)/1000L).coerceAtLeast(0L) }?:0
                    val rf=File(dir,"${id}_original.wav");raw=rf;rawWriter=WavWriter(rf,rate)
                    val tf=File(dir,"${id}_treated.wav");treated=tf;treatedWriter=WavWriter(tf,rate)
                    aligner=TimelineAligner(rate)
                    if(!guardPermits){reopenAt=micStartMs;micStatus="Voice chat priority: microphone released"}
                    else if(micStatus=="Starting")micStatus=if (hybridActive) "Capturing via REK Control (Hybrid)" else "Capturing"
                    if(hybridActive)diagnostic.note("Hybrid Mic: app input=${selectedInput()}; Shizuku mic disabled")
                } else {
                    m.shutdown();mic=null
                    micStatus="Unavailable: microphone could not be opened"
                    if(screen==null)throw IllegalStateException(micStatus)
                }
            }
            val started = SystemClock.elapsedRealtime()
            var nextUpdate = 0L
            var nextMixerTick = 0L
            var nextSpaceCheck = 0L
            var nextAlign = 0L
            var nextVolumeTick = 0L
            // Media-volume reference: the phone volume at recording start counts as 100%,
            // so starting at half volume does not halve the game in the recording; only
            // changes from there are followed. Re-armed if the option is toggled live.
            // One follower per phone stream: media -> game/combined, voice-call -> split
            // call channel. Reference = volume at recording start (100%); only changes
            // are followed. Zero/mute silences that channel in the recording.
            class StreamFollower(val stream: Int, val note: (Float) -> Unit) {
                var refIndex = -1; var refDb = 0f; var wasOn = false
                fun db(index: Int): Float = if (index <= 0) -120f else runCatching {
                    manager.getStreamVolumeDb(stream, index, mediaOutputType(manager))
                }.getOrDefault(-120f)
                fun poll(on: Boolean) {
                    if (!on) { if (wasOn) { wasOn = false; refIndex = -1; note(1f) }; return }
                    val index = manager.getStreamVolume(stream)
                    if (stream == AudioManager.STREAM_MUSIC) {
                        val frac = index.toFloat() / manager.getStreamMaxVolume(stream).coerceAtLeast(1)
                        if (frac > maxMediaFraction) maxMediaFraction = frac
                    }
                    val muted = runCatching { manager.isStreamMute(stream) }.getOrDefault(false)
                    if (!wasOn || refIndex < 0) {
                        wasOn = true; refIndex = index; refDb = db(index)
                        note(if (index <= 0 || muted) 0f else 1f); return
                    }
                    // Proportional to the volume index: Samsung's dB curve was so
                    // compressed that 50/100/150 sounded the same (beta3). Index ratio
                    // is perceptible: half the steps = half the level. Capped at 1.
                    note(when {
                        index <= 0 || muted -> 0f
                        refIndex <= 0 -> (index.toFloat() / manager.getStreamMaxVolume(stream).coerceAtLeast(1)).coerceIn(0f, 1f)
                        else -> (index.toFloat() / refIndex).coerceIn(0f, 1f)
                    })
                }
            }
            val mediaFollower = StreamFollower(AudioManager.STREAM_MUSIC) { noteMediaGain(it) }
            val callFollower = StreamFollower(AudioManager.STREAM_VOICE_CALL) { noteCallGain(it) }
            fun pollMediaVolume() {
                // Always track peak media fraction: >80% (Pedro's 150) = strong bleed mode
                val frac = manager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() /
                    manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                if (frac > maxMediaFraction) maxMediaFraction = frac
                mediaFollower.poll(followMediaVolume); callFollower.poll(followCallVolume)
            }
            var lastRead = started
            val processor = MicGain(gain, agc, rate)
            val voiceGate = denoiser?.let { SilenceGate(rate) }
            val precisionGate = PrecisionNoiseGate(rate, GateIntensity.from(gateMode))
            val frame = FloatArray(frameSize)
            val zeros = FloatArray(frameSize)
            var pos = 0
            var input = -120f
            var output = -120f
            var silenced: Boolean? = null
            while (running.get()) {
                val now = SystemClock.elapsedRealtime()
                val elapsed = now - started - pausedMs - if (paused) now - pauseAt else 0L
                if (elapsed >= LIMIT_MS || now - started >= LIMIT_MS + 3_600_000L) { message = "Saved (3-hour limit)"; break }
                if (now >= nextSpaceCheck) {
                    nextSpaceCheck = now + 5000
                    if (dir.usableSpace in 0 until MIN_FREE_BYTES) { message = "Saved (storage almost full)"; break }
                }
                val sc = screen
                if (sc != null && pauseWanted.get() != paused) {
                    if (pauseWanted.get()) {
                        playback?.setPaused(true); runCatching { shell?.setPaused(true) }; sc.pause(); pauseAt = now; paused = true
                        notePause(true)
                    } else {
                        sc.resume(); playback?.setPaused(false); runCatching { shell?.setPaused(false) }; val gap = now - pauseAt; pausedMs += gap; micPausedMs += gap; paused = false
                        notePause(false)
                    }
                    pos = 0
                }
                if (!paused) sc?.pollRotation(now)?.let { diagnostic.note(it) }
                val m = mic
                if (m != null) {
                    // Inspect ALL physical microphone sessions, including games that stay in MODE_NORMAL.
                    if(now>=nextGuardPoll) {
                        nextGuardPoll=now+100
                        val snapshot=externalMicrophones(manager,setOfNotNull(m.record?.audioSessionId,playback?.sessionId))
                        externalMicActive=snapshot.active
                        smartCommunication.set(appSmartMode.observe(now,snapshot.activity))
                        recovery.setCall(snapshot.active)
                        if(snapshot.telephony)guard.blockUntilIdle("telephone call has priority")
                        val ownSilenced=m.silenced()
                        if(externalMicActive&&ownSilenced==true)guard.blockUntilIdle("REK microphone silenced by Android")
                        if(hybridActive && snapshot.active && !HybridMicPolicy.share(hybridControlsAuthorized(),snapshot.telephony,snapshot.others!=null))
                            guard.blockUntilIdle("Hybrid: control or recording configuration unavailable")
                        val allowed=guard.mayCapture(now,snapshot.others,snapshot.inCall,
                            authorizedVoip=hybridActive && snapshot.communication && hybridControlsAuthorized(),
                            healthyInput=hybridActive && m.record!=null && ownSilenced==false && now-lastRead<=1000L)
                        if(hybridActive && guard.reason!=hybridGuardReason){
                            hybridGuardReason=guard.reason
                            diagnostic.note("Hybrid guard: ${guard.reason}; external=${snapshot.others?.size?:-1}; silenced=$ownSilenced; controls=${hybridControlsAuthorized()}")
                        }
                        if(!allowed) {
                            if(m.record!=null) {
                                m.close();pos=0;input=-120f;output=-120f;appVoicePeakDb=-120f
                                diagnostic.note("Voice chat priority: app microphone released")
                            }
                            reopenAt=now
                            micStatus="Voice chat priority: microphone released"
                        } else if(!guardPermits) {reopenAt=now;micStatus="Reconnecting"}
                        guardPermits=allowed
                    }
                    if (guardPermits && m.record == null && reopenAt in 0..now) {
                        reopenAt = try { m.open(selectedInput()); micStatus = if(hybridActive) "Capturing via REK Control (Hybrid)" else "Capturing"; lastRead = now; pos = 0; -1L }
                        catch (e: Exception) {
                            diagnostic.note("reopen ${selectedInput()} failed: ${e.javaClass.simpleName}")
                            if(hybridActive){
                                if(externalMicActive){guard.blockUntilIdle("Hybrid input reopen failed");guardPermits=false;now}
                                else {micStatus="Unavailable: hybrid microphone";-1L}
                            }else if (recovery.onFailure("reopen failed") == null) { micStatus = "Unavailable: microphone lost"; -1L } else now + recovery.backoffMs()
                        }
                    }
                    if (m.record != null) {
                        val n = m.read(frame, pos, frame.size - pos)
                        if (n > 0) {
                            tickRead += n
                            var live = false
                            for (k in pos until pos + n) if (frame[k] != 0f) { live = true; break }
                            if (live) tickNonZero += n
                            pos += n; lastRead = now
                        }
                        else if (n < 0 || now - lastRead > 3000) {
                            val reason = if (n < 0) "read error $n" else "no frames for 3 s"
                            m.close(); pos = 0
                            if(externalMicActive){guard.blockUntilIdle();guardPermits=false;reopenAt=now;micStatus="Voice chat priority: microphone released"}
                            else reopenAt = if (hybridActive || recovery.onFailure(reason) == null) { micStatus = "Unavailable: $reason"; -1L } else now + recovery.backoffMs()
                            if (reopenAt >= 0) micStatus = "Reconnecting ($reason)"
                        } else Thread.sleep(3)
                        if (pos == frame.size) {
                            if (!paused) {
                                val muted = muteWanted.get()
                                input = if (muted) -120f else AudioMath.db(AudioMath.rms(frame))
                                val recorded = if (muted) zeros else frame
                                rawWriter?.write(recorded)
                                denoiser?.residualGain = (100f - denoiseIntensity) / 100f
                                val filtered = denoiser?.processFrame(recorded) ?: recorded
                                processor.maxDb = liveGain + if (smartCommunication.get() && manager.mode == AudioManager.MODE_IN_COMMUNICATION) 8f else 0f
                                precisionGate.intensity = GateIntensity.from(gateMode)
                                val processed = if (muted) zeros else processor.process(precisionGate.process(filtered), voiceGate?.update(recorded))
treatedWriter?.write(processed)
                                if (monitorEnabled && !muted) monitor?.let { it.volume = monitorVolume; it.write(processed) }
                                aligner?.advance(frame.size.toLong())
                                output = AudioMath.db(AudioMath.rms(processed)); count += frame.size
                                val vpk = AudioMath.db(AudioMath.peak(processed)); if (vpk > appVoicePeakDb) appVoicePeakDb = vpk
                                voiceLevelTracker.add(processed)
                                if (!muted) diagnostic.observe(input, output, frame.size)
                            }
                            pos = 0
                        }
                    } else Thread.sleep(10)
                    // Keep the mic track on the video timeline across stalls and reconnects.
                    val al = aligner
                    if (al != null && !paused && now >= nextAlign) {
                        var missing = al.pad(now - micStartMs - micPausedMs)
                        if (missing > 0) diagnostic.padded(missing * 1000 / rate)
                        while (missing > 0) {
                            val k = minOf(missing, frameSize.toLong()).toInt()
                            val z = if (k == frameSize) zeros else FloatArray(k)
                            rawWriter?.write(z); treatedWriter?.write(z); al.advance(k.toLong(), true); count += k; missing -= k
                        }
                        nextAlign = now + 100
                    }
                } else Thread.sleep(20)
                if (!paused && now >= nextVolumeTick) {
                    nextVolumeTick = now + 100
                    pollMediaVolume()
                }
                if (now >= nextMixerTick) {
                    // Fast mixer levels (~50 ms, ~20 Hz): read + reset the peak atomics and
                    // publish for the bars. Only atomic reads and one flow publication, so
                    // the capture loop pays nothing measurable; the 250 ms ProbeState tick
                    // below reuses this window instead of resetting peaks again, and the
                    // overlay still renders at 250 ms (the UI animates between windows).
                    nextMixerTick = now + 50
                    val voicePk = maxOf(appVoicePeakDb, shellVoicePeakDb.getAndSet(-120f))
                    appVoicePeakDb = -120f
                    val stream1Pk = shellCallPeakDb.getAndSet(-120f)
                    val stream2Pk = shellGamePeakDb.getAndSet(-120f)
                    val playbackPk = playback?.consumePeakDb() ?: -120f
                    _mixerLevels.value = MixerLevels(
                        voicePeakDb = voicePk.takeIf { it > -119f },
                        callPeakDb = if (shellSplit) stream1Pk.takeIf { it > -119f } else null,
                        gamePeakDb = (when {
                            shellSplit -> stream2Pk
                            shellCallFile != null -> stream1Pk
                            else -> playbackPk
                        }).takeIf { it > -119f },
                        atMs = now, mediaGain = currentMediaGain)
                }
                if (now >= nextUpdate) {
                    val config = mic?.configuration()
                    silenced = mic?.silenced()
                    val audioCall = manager.mode == AudioManager.MODE_IN_COMMUNICATION || manager.mode == AudioManager.MODE_IN_CALL
                    // The capture loop protects games even outside MODE_IN_COMMUNICATION.
                    // "Dead" audio: Android reports silencing inconsistently, so exact-zero frames or
                    // fewer than half the expected samples during a call count as silenced too.
                    val tickMs = (now - lastTick).coerceAtLeast(1)
                    val delivered = tickRead.toDouble() / (rate * tickMs / 1000.0)
                    val dead = silenced == true || (smartCommunication.get() && m?.record != null && lastTick > 0 && (tickNonZero == 0L || delivered < 0.5))
                    val key = if (m?.record == null) "" else "${m?.sourceName} | dev ${(m?.configuration()?.audioDevice ?: m?.record?.routedDevice)?.type ?: "?"} | call=${smartCommunication.get()}"
                    if (key != segKey) { flushSegment(now); segKey = key; segStart = now; segRead = 0; segNonZero = 0; segSilenced = 0; segTicks = 0 }
                    segRead += tickRead; segNonZero += tickNonZero; segTicks++; if (dead) segSilenced++
                    tickRead = 0; tickNonZero = 0; lastTick = now
                    if (!hybridActive && m != null && m.record != null && guardPermits && !externalMicActive && !paused && !muteWanted.get()) {
                        recovery.onSilenced(dead, now, smartCommunication.get())?.let { next ->
                            diagnostic.note("audio dead during call; trying $next")
                            m.close(); pos = 0; reopenAt = now + 150; micStatus = "Switching to $next"
                        }
                    }
                    shell?.let { sh ->
                        val st = kv(runCatching { sh.status() }.getOrDefault(""))
                        shellProtected=st["micProtected"]=="true"
                        if(shellMicFile!=null)st["micCommunication"]?.toBooleanStrictOrNull()?.let{smartCommunication.set(it)}
                        shellYields=st["micYields"]?.toIntOrNull()?:0
                        shellPadMs=st["micPadMs"]?.toLongOrNull()?:0L
                        shellSilenced=st["micSilenced"]?.toBooleanStrictOrNull()
                        shellRoute=st["micRouted"]?.toIntOrNull()?.takeIf{it>=0}
                        val reason=st["micGuardReason"].orEmpty()
                        if(reason!=shellGuardReason&&reason.isNotBlank())diagnostic.note("Shizuku guard: $reason")
                        shellGuardReason=reason
                        shellMicDb = st["micDb"]?.toFloatOrNull() ?: -120f
                        shellCallDb = if (shellCallFile != null) st["callDb"]?.toFloatOrNull() else null
                        shellGameDb = if (shellGameFile != null) st["gameDb"]?.toFloatOrNull() else null
                    }
                    val inCall=smartCommunication.get()||audioCall
                    if(micEnabled&&previousSmartMode!=inCall){
                        previousSmartMode=inCall
                        diagnostic.note("Smart Mic mode: "+if(inCall)"CALL" else "SOLO")
                    }
                    val route = config?.audioDevice ?: m?.record?.routedDevice
                    val status = when {
                        shellProtected||!guardPermits -> "Voice chat priority: microphone released"
                        silenced==true || shellSilenced==true -> "Silenced by Android"
                        else -> micStatus
                    }
                    if (!paused && !muteWanted.get()) diagnostic.observeSystem(manager.mode,
                        if(shellMicFile!=null)shellSilenced else silenced,
                        shellRoute ?: route?.type,
                        if(shellCallFile!=null)maxOf(shellCallDb?:-120f,shellGameDb?:-120f) else playback?.lastDb)
                    val levelsNow = _mixerLevels.value
                    val s = ProbeState(active = true, inputDb = maxOf(input, shellMicDb), outputDb = if (shellMicFile != null && output <= -119f) shellOutDb else output, route = route?.productName?.toString() ?: "-",
                        silenced = if(shellMicFile!=null)shellSilenced else silenced, seconds = elapsed.coerceAtLeast(0) / 1000,
                        message = if (paused) "Paused" else "Recording", audioMode = modeName(manager.mode),
                        playbackStatus = if (shellCallFile != null) "Shizuku: ${shellLabel}" else playbackStatus,
                        playbackDb = if (shellSplit) shellGameDb else shellCallDb ?: playback?.lastDb,
                        micStatus = status, paused = paused,
                        screenReady = sc != null, micMuted = muteWanted.get(), micSource = m?.sourceName ?: if (shellMicFile != null) "SHIZUKU" else "-",
                        micRestarts = recovery.restarts, inCall = inCall, accessibility = RekControlAccessibilityService.instance != null,
                        micPaddedMs = (aligner?.padded ?: 0) * 1000 / rate + shellPadMs, hasMic = micEnabled,
                        guardYields = guard.yields + shellYields, callBlocked = !guardPermits||shellProtected, shizuku = shellLabel,
                        hasPlayback = playback != null || shellCallFile != null,
                        voicePeakDb = levelsNow.voicePeakDb,
                        playbackPeakDb = levelsNow.gamePeakDb,
                        internalMuted = internalMuted,
                        splitInternal = shellSplit,
                        callPeakDb = levelsNow.callPeakDb,
                        gamePeakDb = levelsNow.gamePeakDb,
                        callMuted = callMuted,
                        mediaGain = currentMediaGain, followMediaVolume = followMediaVolume, callGain = currentCallGain, controlMode = controlMode)
                    state.value = s
                    main.post { overlay?.render(s); hybridControlsVisible = overlay?.isVisibleAccessibilityControls() == true; refreshNotification(s) }
                    nextUpdate = now + 250
                }
            }
        } catch (e: Exception) { message = "Capture failed: " + (e.message ?: e.javaClass.simpleName) }
        finally {
            running.set(false)
            _mixerLevels.value = MixerLevels(null, null, null, SystemClock.elapsedRealtime())
            state.value = state.value.copy(finalizing = true, screenReady = false, message = "Finalizing")
            main.post { hybridControlsVisible = false; overlay?.close(); overlay = null }
            flushSegment(SystemClock.elapsedRealtime())
            val screenClips = screen?.finishSegments().orEmpty()
            screen?.rotationWarning?.let { diagnostic.note(it) }
            val rotated = screenClips.size > 1 || screenClips.any { it.startUs > 0L }
            val screenFile = screenClips.singleOrNull()?.takeIf { !rotated }?.file
            internal = playback?.finish()
            runCatching { projection?.stop() }
            var shellSummary = ""
            shell?.let { sh0 ->
                shellSummary = runCatching { sh0.stop() }.getOrElse { "stop failed: " + it.javaClass.simpleName }
                pullRunning.set(false)
                // The puller drains what is left and finishes processing it with the live denoiser.
                runCatching { puller?.join(60_000) }
            }
            runCatching { mic?.shutdown() }; runCatching { denoiser?.close() }; runCatching { monitor?.close() }
            var saved = runCatching { rawWriter?.close() }.isSuccess and runCatching { treatedWriter?.close() }.isSuccess && count > 0
            if (!saved) { raw?.delete(); treated?.delete() }
            // Shizuku: finish shell files, then keep whichever mic track actually holds audio.
            // internalTrack is the game track when split, the combined track when not (or the
            // PlaybackCapture game track without Shizuku); callTrack is split-only.
            var internalTrack: File? = internal
            var internalOffset = playback?.offsetUs ?: 0L
            var callTrack: File? = null
            var callOffset = 0L
            val sh = shell
            if (sh != null) {
                diagnostic.note("Shizuku stop: $shellSummary" + (pullError?.let { " | pull error: $it" } ?: ""))
                if (shellStats.isNotEmpty()) diagnostic.note(shellStats)
                val screenNs = screen?.startedNs ?: 0L
                if (shellSplit) {
                    shellCallFile?.let { f ->
                        WavFiles.patch(f, rate)
                        if (WavFiles.samples(f) > 0) { callTrack = f; callOffset = ((shellCallStartNs - screenNs) / 1000).coerceAtLeast(0) }
                    }
                    shellGameFile?.let { f ->
                        WavFiles.patch(f, rate)
                        if (WavFiles.samples(f) > 0) { internalTrack = f; internal = f; internalOffset = ((shellGameStartNs - screenNs) / 1000).coerceAtLeast(0) }
                    }
                    diagnostic.note("Split tracks kept: call=${callTrack != null}, game=${internalTrack != null}")
                } else {
                    shellCallFile?.let { f ->
                        WavFiles.patch(f, rate)
                        if (WavFiles.samples(f) > 0) { internalTrack = f; internal = f; internalOffset = ((shellCallStartNs - screenNs) / 1000).coerceAtLeast(0) }
                    }
                }
                shellMicFile?.let { f ->
                    WavFiles.patch(f, rate)
                    val shellRatio = WavFiles.liveRatio(f, rate)
                    val appRatio = if (saved) WavFiles.liveRatio(raw, rate) else 0.0
                    diagnostic.note("Mic audio present: app %.0f%% vs Shizuku %.0f%%".format(java.util.Locale.US, appRatio * 100, shellRatio * 100))
                    val live = liveTreatedFile
                    if (shellRatio > 0.02 && !saved && live != null && WavFiles.samples(live) > 0 && puller?.isAlive != true) {
                        raw = f; treated = live; saved = true
                        micOffset = ((shellMicStartNs - screenNs) / 1000).coerceAtLeast(0)
                        diagnostic.note("Using Shizuku mic track (processed live)")
                    } else if (shellRatio > 0.02) {
                        live?.delete()
                        // Fallback: stitch Shizuku + app captures so a block silenced in one is filled by the other.
                        val merged = File(dir, "${id}_voice_merged.wav")
                        val processed = File(dir, "${id}_treated_shizuku.wav")
                        val offline = try { when (model) { "DF3" -> DF3Processor(this); "GTCRN" -> GTCRNProcessor(this); else -> null } } catch (_: Throwable) { null }
                        offline?.silenceThresholdDb = -50f
                        offline?.residualGain = (100f - denoiseIntensity) / 100f
                        try {
                            val shellOffset = ((shellMicStartNs - screenNs) / 1000).coerceAtLeast(0) * rate / 1_000_000L
                            val appOffset = micOffset * rate / 1_000_000L
                            val mr = WavFiles.mergeBest(f, shellOffset, if (saved) raw else null, appOffset, merged, rate)
                            val start = mr.start
                            diagnostic.note("Merged voice audio present: %.0f%% | filled from app: %.1f%% of blocks, %d switches | app lag %.1f ms, level %+.1f dB".format(java.util.Locale.US,
                                WavFiles.liveRatio(merged, rate) * 100, if (mr.totalBlocks > 0) 100.0 * mr.filledBlocks / mr.totalBlocks else 0.0, mr.switches, mr.lagSamples * 1000.0 / rate, mr.gainDb))
                            WavFiles.processVoice(merged, processed, rate, frameSize, offline, liveGain, agc, gateIntensity = GateIntensity.from(gateMode))
                            raw?.delete(); treated?.delete(); f.delete()
                            raw = merged; treated = processed; saved = true
                            micOffset = start * 1_000_000L / rate
                            diagnostic.note("Using merged Shizuku + app mic track")
                        } catch (e: Exception) { merged.delete(); processed.delete(); diagnostic.note("Shizuku mic processing failed: ${e.javaClass.simpleName}") }
                        finally { runCatching { offline?.close() } }
                    } else f.delete()
                }
            }
            shellLink = null
            if (useShizuku) main.post { ShizukuBridge.unbind() }
            // Mute stretches on the video timeline, closed at the recording end. The mix
            // below silences exactly these stretches per channel; the slider levels stay
            // the channel levels, so unmuting mid-recording restores the slider after it.
            val (voiceMutes, gameMutes, callMutes) = finishMuteAutomation()
            val gameGainAutomation = finishGainAutomation()
            val callGainAutomation = finishCallGainAutomation()
            if (gameGainAutomation.size > 1)
                diagnostic.note("Media volume automation: ${gameGainAutomation.size} points, last gain %.2f".format(java.util.Locale.US, gameGainAutomation.last().gain))
            if (voiceMutes.isNotEmpty() || gameMutes.isNotEmpty() || callMutes.isNotEmpty())
                diagnostic.note("Mixer mute stretches: voice=${voiceMutes.size} game=${gameMutes.size} call=${callMutes.size}")
            if (rotated) {
                val parts=RotationExport.save(this,screenClips,id,
                    RotationSources(if(saved)raw else null,if(saved)treated else null,internalTrack,callTrack,micOffset,internalOffset,callOffset,delay,rate),
                    RotationMix(voiceLevel,gameLevel,callLevel,masterLevel,duckDb,autoBalance,gain,agc,gateMode,maxMediaFraction>0.8f,
                        voiceMutes,gameMutes,callMutes,gameGainAutomation,callGainAutomation),
                    autoGallery,{diagnostic.note(it)},{state.value=state.value.copy(saveProgress=it)})
                val lastPart=parts.lastOrNull()
                video=lastPart?.file;galleryUri=lastPart?.uri
                galleryStatus=if(galleryUri!=null)"saved" else if(autoGallery)"kept in app" else null
                raw=lastPart?.raw;treated=lastPart?.treated;internal=lastPart?.game;saved=raw!=null
                message=if(parts.all{it.success})"Saved (${parts.size} orientation clips)" else "Saved clips; some export failed"
            } else if (screenFile != null) {
                if (saved || internalTrack != null || callTrack != null) {
                    val final = File(dir, "${id}_rek.mp4")
                    val started0 = SystemClock.elapsedRealtime()
                    // Auto-balance other side: the call when split, else game/combined.
                    val otherDb = when {
                        callTrack != null -> callLevelTracker.db
                        shellSplit && internalTrack != null && internalTrack == shellGameFile -> gameLevelTracker.db
                        !shellSplit && internalTrack != null && internalTrack == shellCallFile -> callLevelTracker.db
                        else -> playback?.level?.db
                    }
                    val levels = voiceLevelTracker.db to otherDb
                    var lastShown = -1
                    val onProgress: (Float) -> Unit = { f ->
                        val pct = (f * 100).toInt()
                        if (pct != lastShown) { lastShown = pct; state.value = state.value.copy(saveProgress = f) }
                    }
                    // Beta 20: write the final MP4 straight into the gallery (one copy of the video instead of two).
                    var gallery: Pair<android.net.Uri, ParcelFileDescriptor>? = null
                    if (autoGallery) gallery = runCatching { GalleryExport.begin(this, id) }.onFailure { galleryStatus = "failed: " + it.javaClass.simpleName }.getOrNull()
                    // beta5: speaker bleed in the voice track duplicates game/call audio
                    // (delayed through the room). Cancel it against the recorded internal
                    // reference before mixing; headphones/no-bleed leaves voice untouched.
                    var voiceForMix = treated
                    if (saved && treated != null && (internalTrack != null || callTrack != null)) {
                        val noBleed = File(dir, "${id}_treated_nobleed.wav")
                        val refs = listOfNotNull(
                            internalTrack?.let { BleedCanceller.Ref(it, internalOffset) },
                            callTrack?.let { BleedCanceller.Ref(it, callOffset) })
                        val bleed = runCatching {
                            BleedCanceller.cancelFile(treated!!, micOffset, refs, rate, noBleed, strong = maxMediaFraction > 0.8f)
                        }.onFailure { diagnostic.note("Bleed cancel failed: ${it.javaClass.simpleName}") }.getOrNull()
                        if (bleed != null) diagnostic.note("Bleed: ${bleed.summary()}")
                        if (bleed?.applied == true) voiceForMix = noBleed else noBleed.delete()
                    }
                    try {
                        val balance = Mp4Audio.join(screenFile, if (saved) voiceForMix else null, internalTrack, rate, micOffset, delay, internalOffset,
                            if (gallery == null) final else null, voiceLevel, gameLevel, masterLevel, duckDb, autoBalance,
                            gallery?.second?.fileDescriptor, if (levels.first != null || levels.second != null) levels else null,
                            call = callTrack, callOffsetUs = callOffset, callMix = callLevel,
                            voiceMutes = voiceMutes, gameMutes = gameMutes, callMutes = callMutes,
                            gameGainAutomation = gameGainAutomation, callGainAutomation = callGainAutomation,
                            progress = onProgress)
                        if (!balance.isNaN()) diagnostic.note("Auto balance: voice %+.1f dB".format(java.util.Locale.US, balance))
                        val g = gallery
                        if (g != null) {
                            runCatching { g.second.close() }
                            GalleryExport.publish(this, g.first)
                            galleryUri = g.first.toString(); galleryStatus = "saved"; video = null
                        } else video = final
                        screenFile.delete()
                        diagnostic.note("Saved in %.1f s".format(java.util.Locale.US, (SystemClock.elapsedRealtime() - started0) / 1000.0) + if (g != null) " (written straight to gallery)" else "")
                    } catch (e: Exception) {
                        gallery?.let { runCatching { it.second.close() }; GalleryExport.abort(this, it.first) }
                        final.delete(); video = screenFile; message = "Audio mux failed; video only"
                        diagnostic.note("Mux failed: ${e.javaClass.simpleName}: ${e.message}")
                    }
                    if (voiceForMix != null && voiceForMix != treated) voiceForMix.delete()
                } else { video = screenFile; message = "Video saved without audio" }
            }
            val finished = video
            if (!rotated && autoGallery && finished != null && galleryUri == null) {
                try { galleryUri = GalleryExport.saveVideo(this, finished).toString(); galleryStatus = "saved" }
                catch (e: Exception) { galleryStatus = "failed: " + e.javaClass.simpleName }
            }
            // Beta 21: remember the separate tracks + mix settings so "Limpar ruído (IA)" can
            // later clean only the microphone track and remix with internal audio untouched.
            if (!rotated && saved && raw != null) {
                RecordingTracksStore.write(this, RecordingTracks(
                    id = id, rawVoice = raw!!, treatedVoice = treated, internal = internalTrack,
                    call = callTrack,
                    rate = rate, micOffsetUs = micOffset, internalOffsetUs = internalOffset,
                    callOffsetUs = callOffset,
                    voiceMix = voiceLevel, gameMix = gameLevel,
                    callMix = callLevel, masterMix = masterLevel,
                    voiceMutes = voiceMutes, gameMutes = gameMutes, callMutes = callMutes,
                    gameGainAutomation = gameGainAutomation, callGainAutomation = callGainAutomation,
                    duckDb = duckDb, autoBalance = autoBalance, gainDb = gain, agc = agc, gateMode = gateMode,
                    exact = true))
            }
            diagnostic.note("Voice chat guard: app yields=${guard.yields}, shell yields=$shellYields, blocked=${guard.blocked||shellProtected}")
            recovery.proven?.let { getSharedPreferences("rek_runtime", MODE_PRIVATE).edit().putString("callSource", it).apply() }
            diagnostic.note("Source that worked in this call: ${recovery.proven ?: "none"}")
            recovery.log.forEach { diagnostic.note(it) }
            diagnostic.note("Mic padded total: app=${(aligner?.padded ?: 0) * 1000 / rate} ms, shell=${kv(shellSummary)["micPadMs"] ?: shellPadMs} ms | Playback padded: ${playback?.paddedMs ?: 0} ms | Playback had signal: ${playback?.hadSignal ?: (kv(shellSummary)["gameSignal"]=="true" || kv(shellSummary)["callSignal"]=="true")}")
            diagnostic.note("Accessibility service connected at end: ${RekControlAccessibilityService.instance != null}")
            val last = state.value
            val report = diagnostic.report(Build.MODEL, Build.VERSION.SDK_INT, MicCapture.sourceId(if(hybridActive) "VOICE_RECOGNITION" else preferredSource), model, gain, rate, last.seconds, message, internal != null, last.micStatus)
            runCatching { DiagnosticHistory.save(this,report) }
            main.post {
                worker = null
                state.value = last.copy(active = false, finalizing = false, saveProgress = null, paused = false, screenReady = false, message = message,
                    raw = if (saved) raw else null, treated = if (saved) treated else null, internal = internal, video = video, micMuted = false, report = report, galleryUri = galleryUri, galleryStatus = galleryStatus,
                    playbackStatus = if (playbackEnabled && data != null && internal == null) "Unavailable or no data" else playbackStatus)
                stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
            }
        }
    }
    private fun builtinMic(manager: AudioManager): android.media.AudioDeviceInfo? = runCatching {
        manager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC }
    }.getOrNull()
    /** Input device matching the call's communication device (Android 12+), or null. */
    private fun communicationInput(manager: AudioManager): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT < 31) return null
        val out = manager.communicationDevice ?: return null
        val wanted = when (out.type) {
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> AudioDeviceInfo.TYPE_BUILTIN_MIC
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> AudioDeviceInfo.TYPE_BUILTIN_MIC
            else -> out.type
        }
        return manager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == wanted }
    }
    override fun onDestroy() { running.set(false); overlay?.close(); overlay = null; super.onDestroy() }
}
