package com.poise.android.rek

import android.Manifest
import android.content.pm.PackageManager
import android.view.Surface
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadataRetriever
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import com.pedro.library.generic.GenericStream
import com.pedro.library.view.GlInterface
import com.pedro.library.view.GlStreamInterface
import android.content.res.Configuration
import com.pedro.library.util.sources.video.ScreenSource
import com.pedro.library.base.recording.RecordController
import java.util.concurrent.Executors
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
    val micIssue: String? = null, val aiModel: String = "Off", val clipping: Boolean = false,
    val advanced: Boolean = false, val splitCall: Boolean = false, val callGain: Float = .65f,
    val callMuted: Boolean = false, val callPeakDb: Float? = null,
    val scene: String = LiveSceneKind.GAMEPLAY.name, val sceneWidth: Int = 0, val sceneHeight: Int = 0,
    val scenePending: Boolean = false, val sceneIssue: Boolean = false,
    val browserStatus: String = "off", val browserPlacement: LiveLayerPlacement = LiveLayerPlacement(),
    val cameraStatus: String = "off", val cameraPlacement: LiveLayerPlacement = LiveLayerPlacement(x = 100f, y = 100f, size = 28f),
    val cameraFront: Boolean = true, val cameraMirror: Boolean = true,
    val voicePeakAt: Long = 0L, val avatarStatus: String = "off", val avatarTalking: Boolean = false,
    val avatarConfig: LiveAvatarConfig = LiveAvatarConfig(), val avatarTracking: String = "off",
    val remoteStatus: String = "off", val remoteName: String? = null,
    val remotePlacement: LiveLayerPlacement = LiveLayerPlacement(x = 100f,y = 100f,size = 28f),
    val programStatus: String = "off", val programPeerName: String? = null,
    val chatStatus: String = "off",val remoteControls: Boolean = false,val tracksStatus: String = "off",
    val controlMode: String = "MIX", val studioSceneId: String? = null, val studioSceneName: String? = null, val offline: Boolean = false, val studioTracking: Boolean = false, val captureLayout:StudioCaptureLayout=StudioCaptureLayout()) {
    val busy get() = phase in listOf("starting", "connecting", "live", "stopping")
}

/** Separate foreground session: one MediaProjection and one encoded master mix.
 * The established multitrack recorder is not started alongside this pipeline. */
class RekLiveService : Service() {
    companion object {
        const val START = "com.rek.live.START"
        const val STOP = "com.rek.live.STOP"
        const val SCENE = "com.rek.live.SCENE"
        const val STUDIO_SCENE = "com.rek.live.STUDIO_SCENE"
        const val BROWSER = "com.rek.live.BROWSER"
        const val CAMERA = "com.rek.live.CAMERA"
        const val AVATAR = "com.rek.live.AVATAR"
        const val REMOTE_CAMERA = "com.rek.live.REMOTE_CAMERA"
        const val PROGRAM = "com.rek.live.PROGRAM"
        const val CHAT = "com.rek.live.CHAT"
        const val CONTROL = "com.rek.live.CONTROL"
        private const val CHANNEL = "rek_live"
        private const val NOTIFICATION = 2303
        internal val state = MutableStateFlow(LiveStatus())
        @Volatile private var studioSourceLayers: Map<StudioSource,LiveVisualLayer> = emptyMap()
        @Volatile private var studioFaceTracker: LiveFaceMotion? = null
        @Volatile private var studioChat = CompanionChatSnapshot("off")
        internal fun studioChatSnapshot(): CompanionChatSnapshot = studioChat
        internal fun studioMotion(): AvatarMotion = studioFaceTracker?.current(SystemClock.elapsedRealtime()) ?: AvatarMotion()
        internal fun drawStudioSource(source: StudioSource, canvas: android.graphics.Canvas, rect: android.graphics.RectF, alpha: Int, mode:StudioScaleMode): Boolean =
            studioSourceLayers[source]?.drawStudioFrame(canvas,rect,alpha,mode) ?: false
        internal fun setCaptureLayout(layout:StudioCaptureLayout) {
            state.update { if(it.phase=="live")it.copy(captureLayout=layout.sanitized()) else it }
        }
        internal fun setControlMode(value: String) { state.update { if (it.busy && it.audio != "mic") it.copy(controlMode = LiveVolumeControl.mode(value)) else it } }
        internal fun setGain(value: Float) { state.update { if (it.busy && it.controlMode != "BASIC") it.copy(gain = value.coerceIn(0f, 1.5f)) else it } }
        internal fun setMuted(muted: Boolean) { state.update { if (it.busy) it.copy(muted = muted, peakDb = if (muted) null else it.peakDb) else it } }
        internal fun setChannelGain(voice: Boolean, value: Float) {
            state.update { if (!it.busy || it.controlMode == "BASIC") it else if (voice) it.copy(voiceGain = value.coerceIn(0f, 1.5f))
                else it.copy(gameGain = value.coerceIn(0f, 1.5f)) }
        }
        internal fun setCallGain(value: Float) {
            state.update { if (it.busy && it.splitCall && it.controlMode != "BASIC") it.copy(callGain = value.coerceIn(0f, 1.5f)) else it }
        }
        internal fun setCallMute(muted: Boolean) {
            state.update { if (it.busy && it.splitCall) it.copy(callMuted = muted, callPeakDb = if (muted) null else it.callPeakDb) else it }
        }
        internal fun setChannelMute(voice: Boolean, muted: Boolean) {
            state.update { if (!it.busy) it else if (voice) it.copy(voiceMuted = muted, voicePeakDb = if (muted) null else it.voicePeakDb)
                else it.copy(gameMuted = muted, gamePeakDb = if (muted) null else it.gamePeakDb) }
        }
    }
    private val handler = Handler(Looper.getMainLooper())
    private var stream: RtmpDisplay? = null
    private var localFile: File? = null
    @Volatile private var isolated: LiveTrackWriter? = null
    private var voiceInput: LiveVoiceInput? = null
    private var directVoice: LiveVoiceProcessor? = null
    @Volatile private var generation = 0
    @Volatile private var finishing = false
    private var advanced = false
    private var sessionStarted = false
    private val advancedExecutor by lazy { Executors.newSingleThreadExecutor() }
    @Volatile private var advancedStream: GenericStream? = null
    private var advancedAudio: ShellLiveAudio? = null
    private var advancedProjection: MediaProjection? = null
    private var acquiredShell: IRekShell? = null
    private var acquiredProcessor: LiveVoiceProcessor? = null
    private val studioLock = Any()
    @Volatile private var studioWorker: Thread? = null
    @Volatile private var studioAudio: StudioAudioBank? = null
    @Volatile private var sceneFilter: LiveSceneFilter? = null
    @Volatile private var sceneGl: GlInterface? = null
    @Volatile private var captureContentSize=0 to 0
    @Volatile private var captureResizeKnown=false

    @Suppress("DEPRECATION")
    private fun readDisplaySize():Pair<Int,Int> {
        val m=DisplayMetrics()
        getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(m)
        return m.widthPixels.coerceAtLeast(1) to m.heightPixels.coerceAtLeast(1)
    }
    private fun capturedResize(width:Int,height:Int,id:Int) {
        if(width>0&&height>0&&!finishing&&generation==id){
            captureResizeKnown=true
            captureContentSize=width to height
        }
    }
    override fun onConfigurationChanged(newConfig:Configuration) {
        super.onConfigurationChanged(newConfig)
        // Android 14+ provides the shared app/display's actual content size, which takes precedence.
        if(!captureResizeKnown&&sessionStarted&&!finishing)captureContentSize=readDisplaySize()
    }
    private var sceneSerial = 0L
    @Volatile private var browserConfig: LiveBrowserConfig? = null
    @Volatile private var browserLayer: LiveVisualLayer? = null
    private var browserSource: LiveBrowserSource? = null
    private var browserSerial = 0L
    @Volatile private var cameraConfig: LiveCameraConfig? = null
    @Volatile private var cameraLayer: LiveVisualLayer? = null
    private var cameraSource: LiveCameraSource? = null
    private var cameraSerial = 0L
    @Volatile private var avatarEnabled = false
    @Volatile private var avatarLayer: LiveVisualLayer? = null
    private var avatarSource: LiveAvatarSource? = null
    private var avatarSerial = 0L
    private var avatarCameraAllowed = false
    private var avatarCameraRotation = 0
    @Volatile private var remoteLease: CompanionLiveLease? = null
    @Volatile private var remoteLayer: LiveVisualLayer? = null
    private var remoteSource: CompanionLiveSource? = null
    private var remoteBinding: RemoteLayerBinding? = null
    private var remoteSerial = 0L
    @Volatile private var remoteCameraRequested = false
    @Volatile private var programRequested = false
    @Volatile private var programFilter: LiveProgramMonitor? = null
    private var companionWatchStarted = false
    private var chatSource: LiveChatSource? = null
    private var chatSerial = 0L
    private var pendingChat: LiveChatConfig? = null
    private val pt get() = Locale.getDefault().language == "pt"
    private fun t(a: String, b: String) = if (pt) a else b

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CONTROL) {
            if (!sessionStarted) stopSelf()
            else if (!finishing && intent.getStringExtra("command") == "revoke") {
                remoteLease?.remoteControls = false
                remoteLease?.host?.setControls(null)
                state.update { it.copy(remoteControls = false) }
            }
            return START_NOT_STICKY
        }
        if (intent?.action == CHAT) {
            if (!sessionStarted) stopSelf()
            else if (!finishing && intent.getStringExtra("command") == "stop") stopChat("off")
            return START_NOT_STICKY
        }
        if (intent?.action == PROGRAM) {
            if (!sessionStarted) stopSelf()
            else if (!finishing && state.value.phase == "live" && programRequested && remoteLease != null) {
                when (intent.getStringExtra("command")) {
                    "hide" -> {
                        remoteLease?.host?.setProgramEnabled(false)
                        state.update { it.copy(programStatus = "hidden") }
                    }
                    "show" -> {
                        remoteLease?.host?.setProgramEnabled(true)
                        state.update { it.copy(programStatus = "enabled") }
                    }
                    "disconnect" -> disconnectCompanionPeer(remoteLease?.programPeer?.id)
                }
            }
            return START_NOT_STICKY
        }
        if (intent?.action == REMOTE_CAMERA) {
            if (!sessionStarted) stopSelf()
            else if (!finishing && state.value.phase == "live" && remoteCameraRequested && remoteLease != null) {
                when (intent.getStringExtra("command")) {
                    "hide" -> hideRemote("hidden")
                    "show" -> startRemote()
                    "disconnect" -> disconnectCompanionPeer(remoteLease?.cameraPeer?.id)
                    "apply" -> {
                        val current = state.value.remotePlacement
                        val layout = current.copy(x = intent.getFloatExtra("x",current.x),
                            y = intent.getFloatExtra("y",current.y),size = intent.getFloatExtra("size",current.size),
                            opacity = intent.getFloatExtra("opacity",current.opacity)).sanitized()
                        remoteBinding?.placement(layout)
                        state.update { it.copy(remotePlacement = layout) }
                    }
                }
            }
            return START_NOT_STICKY
        }
        if (intent?.action == AVATAR) {
            if (!sessionStarted) stopSelf()
            else if (!finishing && state.value.phase == "live" && avatarEnabled) {
                when (intent.getStringExtra("command")) {
                    "hide" -> hideAvatar("hidden")
                    "show" -> startAvatar()
                    "calibrate" -> avatarSource?.recalibrate()
                    "apply" -> {
                        val config = state.value.avatarConfig
                        val layout = config.placement.copy(x = intent.getFloatExtra("x",config.placement.x),
                            y = intent.getFloatExtra("y",config.placement.y),
                            size = intent.getFloatExtra("size",config.placement.size),
                            opacity = intent.getFloatExtra("opacity",config.placement.opacity))
                        val updated = config.copy(placement = layout,
                            thresholdDb = intent.getFloatExtra("threshold",config.thresholdDb),
                            holdMs = intent.getIntExtra("hold",config.holdMs),
                            motionStrength = intent.getFloatExtra("motionStrength",config.motionStrength)).sanitized()
                        avatarLayer?.setPlacement(updated.placement)
                        state.update { it.copy(avatarConfig = updated) }
                    }
                }
            }
            return START_NOT_STICKY
        }
        if (intent?.action == CAMERA) {
            if (!sessionStarted) stopSelf()
            else if (!finishing && state.value.phase == "live" && cameraConfig != null) {
                when (intent.getStringExtra("command")) {
                    "hide" -> hideCamera("hidden")
                    "show" -> startCamera()
                    "apply" -> {
                        val current = state.value.cameraPlacement
                        val layout = current.copy(x = intent.getFloatExtra("x", current.x),
                            y = intent.getFloatExtra("y", current.y), size = intent.getFloatExtra("size", current.size),
                            opacity = intent.getFloatExtra("opacity", current.opacity)).sanitized()
                        cameraLayer?.setPlacement(layout)
                        state.update { it.copy(cameraPlacement = layout) }
                    }
                }
            }
            return START_NOT_STICKY
        }
        if (intent?.action == BROWSER) {
            if (!sessionStarted) stopSelf()
            else if (!finishing && state.value.phase == "live" && browserConfig != null) {
                when (intent.getStringExtra("command")) {
                    "hide" -> hideBrowser("hidden")
                    "show" -> startBrowser()
                    "apply" -> {
                        val current = state.value.browserPlacement
                        val layout = current.copy(x = intent.getFloatExtra("x", current.x),
                            y = intent.getFloatExtra("y", current.y), size = intent.getFloatExtra("size", current.size),
                            opacity = intent.getFloatExtra("opacity", current.opacity)).sanitized()
                        browserLayer?.setPlacement(layout)
                        state.update { it.copy(browserPlacement = layout) }
                    }
                }
            }
            return START_NOT_STICKY
        }
        if (intent?.action == STUDIO_SCENE) {
            if (!finishing && state.value.phase == "live") applyStudioScene(intent.getStringExtra("studioSceneId"),LiveTransition.from(intent.getStringExtra("sceneTransition")),intent.getIntExtra("sceneDuration",400))
            return START_NOT_STICKY
        }
        if (intent?.action == SCENE) {
            if (!sessionStarted) stopSelf()
            else if (!finishing && state.value.phase == "live") applyScene(intent)
            return START_NOT_STICKY
        }
        if (intent?.action == STOP) {
            finish(null)
            return START_NOT_STICKY
        }
        if (intent?.action != START) {
            if (stream == null) stopSelf()
            return START_NOT_STICKY
        }
        val remoteToken = intent.getStringExtra("remoteToken")
        intent.removeExtra("remoteToken")
        val chatToken=intent.getStringExtra("chatToken")
        intent.removeExtra("chatToken")
        val chatConfig=StudioChatHandoff.take(chatToken)
        if (sessionStarted || finishing) {
            CompanionLiveHandoff.discard(remoteToken)
            return START_NOT_STICKY
        }
        if (MicService.state.value.active || MicService.state.value.finalizing) {
            CompanionLiveHandoff.discard(remoteToken)
            state.value = LiveStatus("error", message = "recorder_busy")
            stopSelf()
            return START_NOT_STICKY
        }
        val offline = intent.getBooleanExtra("offline",false)
        val dest = LiveDestination.parse(intent.getStringExtra("endpoint").orEmpty(), intent.getStringExtra("key").orEmpty())
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>("projection")
        if ((!offline && dest == null) || data == null) {
            CompanionLiveHandoff.discard(remoteToken)
            state.value = LiveStatus("error", message = "invalid")
            stopSelf()
            return START_NOT_STICKY
        }
        pendingChat = if(offline) null else chatConfig
        studioChat = CompanionChatSnapshot(if(pendingChat!=null) "waiting" else "off")
        val remoteRequested = intent.getBooleanExtra("remoteRequested",false)
        remoteCameraRequested = remoteRequested
        programRequested = intent.getBooleanExtra("programRequested",false)
        remoteLease = if (remoteRequested || programRequested) CompanionLiveHandoff.take(remoteToken) else null
        CompanionLiveHandoff.discard(remoteToken)
        val remotePlacement = LiveLayerPlacement(
            x = intent.getFloatExtra("remoteX",100f),y = intent.getFloatExtra("remoteY",100f),
            size = intent.getFloatExtra("remoteSize",28f),opacity = intent.getFloatExtra("remoteOpacity",100f)).sanitized()
        val trackingRequested = intent.getBooleanExtra("avatar", false) &&
            intent.getBooleanExtra("avatarTracking", false)
        // Never open two local camera sources, even if a malformed intent requests both.
        val cameraRequested = intent.getBooleanExtra("facecam", false) && !trackingRequested
        // The camera type must be declared at the initial, user-authorized foreground start.
        val cameraPermission = Build.VERSION.SDK_INT >= 30 &&
            checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val cameraAllowed = cameraRequested && cameraPermission
        avatarCameraAllowed = trackingRequested && cameraPermission
        val track3DAllowed = intent.getBooleanExtra("track3D",false) && cameraPermission && !cameraRequested && !trackingRequested
        @Suppress("DEPRECATION")
        val rotation = when (getSystemService(WindowManager::class.java).defaultDisplay.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        avatarCameraRotation = rotation
        cameraConfig = if (cameraAllowed) LiveCameraConfig(
            front = intent.getBooleanExtra("cameraFront", true), mirror = intent.getBooleanExtra("cameraMirror", true),
            rotation = rotation, placement = LiveLayerPlacement(
                x = intent.getFloatExtra("cameraX", 100f), y = intent.getFloatExtra("cameraY", 100f),
                size = intent.getFloatExtra("cameraSize", 28f), opacity = intent.getFloatExtra("cameraOpacity", 100f))
        ).sanitized() else null
        val widgetUrl = intent.getStringExtra("browserUrl").orEmpty()
        intent.removeExtra("browserUrl")
        browserConfig = if (widgetUrl.isNotBlank()) LiveBrowserConfig.parse(widgetUrl,
            intent.getFloatExtra("browserX", 100f), intent.getFloatExtra("browserY", 0f),
            intent.getFloatExtra("browserSize", 40f), intent.getBooleanExtra("browserGreen", false),
            intent.getFloatExtra("browserOpacity", 100f)) else null
        val audio = intent.getStringExtra("audio")?.takeIf { RecordingAudioMode.valid(it,offline) }
        if(audio==null) {
            finish("invalid")
            return START_NOT_STICKY
        }
        avatarEnabled = intent.getBooleanExtra("avatar",false)
        val avatarConfig = LiveAvatarConfig(
            LiveLayerPlacement(x = intent.getFloatExtra("avatarX",0f), y = intent.getFloatExtra("avatarY",100f),
                size = intent.getFloatExtra("avatarSize",28f), opacity = intent.getFloatExtra("avatarOpacity",100f)),
            intent.getFloatExtra("avatarThreshold",-38f), intent.getIntExtra("avatarHold",220),
            trackingRequested, intent.getFloatExtra("avatarMotionStrength",.7f)).sanitized()
        val model = intent.getStringExtra("model")?.takeIf { it in setOf("Off", "DF3", "GTCRN") } ?: "Off"
        val source = intent.getStringExtra("micSource") ?: "MIC"
        advanced = RecordingAudioMode.useShell(audio,intent.getBooleanExtra("shizuku",false),Build.VERSION.SDK_INT>=34)
        val pinnedMic = intent.getStringExtra("micPriority") == "CALL"
        val controlMode = if (!RecordingAudioMode.device(audio)) "MIX" else LiveVolumeControl.mode(intent.getStringExtra("controlMode"))
        val audioManager = getSystemService(AudioManager::class.java)
        val phoneVolume = LivePhoneVolume(audioManager)
        val callGain = intent.getFloatExtra("callMix", .65f).coerceIn(0f, 1.5f)
        sessionStarted = true
        val micGain = intent.getFloatExtra("micGain", 12f).coerceIn(0f, 30f)
        val agc = intent.getBooleanExtra("agc", true)
        val gate = intent.getStringExtra("gate") ?: "STANDARD"
        val strength = intent.getFloatExtra("denoiseIntensity", 100f)
        val voiceGain = intent.getFloatExtra("voiceMix", 1f).coerceIn(0f, 1.5f)
        val gameGain = intent.getFloatExtra("gameMix", .65f).coerceIn(0f, 1.5f)
        val master = intent.getFloatExtra("masterMix", 1f).coerceIn(0f, 1.5f)
        val copy = offline || intent.getBooleanExtra("copy", false)
        val wantTracks = copy && audio!="none" && intent.getBooleanExtra("isolatedTracks",false)
        val localId = System.currentTimeMillis()
        val size = intent.getIntExtra("resolution", 720).takeIf { it in listOf(480, 720, 1080) } ?: 720
        val rate = intent.getIntExtra("bitrate", 4).coerceIn(2, 8)
        val format = VideoResolution.liveFormat(intent.getStringExtra("format"))
        val captureLayout=StudioCaptureLayout.read(intent.getStringExtra("captureLayout"))
        captureContentSize=readDisplaySize()
        captureResizeKnown=false
        // Remove credentials from the retained intent as soon as they are parsed.
        intent.removeExtra("key")
        intent.removeExtra("endpoint")
        state.value = LiveStatus("starting", host = if (offline) null else dest?.host, audio = audio, gain = master, offline = offline,
            voiceGain = voiceGain, gameGain = gameGain, aiModel = if (RecordingAudioMode.mic(audio)) model else "Off",
            advanced = advanced, callGain = callGain, controlMode = controlMode, captureLayout=captureLayout,
            browserStatus = if (browserConfig != null) "waiting" else if (widgetUrl.isNotBlank()) "invalid" else "off",
            browserPlacement = browserConfig?.placement ?: LiveLayerPlacement(),
            cameraStatus = if (cameraConfig != null) "waiting" else if (cameraRequested) "unavailable" else "off",
            cameraPlacement = cameraConfig?.placement ?: LiveLayerPlacement(x = 100f, y = 100f, size = 28f),
            cameraFront = cameraConfig?.front ?: true, cameraMirror = cameraConfig?.mirror ?: true,
            avatarStatus = if (avatarEnabled) "waiting" else "off", avatarConfig = avatarConfig, studioTracking = track3DAllowed,
            avatarTracking = if (avatarCameraAllowed) "searching" else if (trackingRequested) "unavailable" else "off",
            remoteStatus = if (remoteRequested) (if (remoteLease != null) "waiting" else "unavailable") else "off",
            remoteName = remoteLease?.cameraPeer?.name,remotePlacement = remotePlacement,
            programStatus = if (programRequested) (if (remoteLease != null) "waiting" else "unavailable") else "off",
            programPeerName = remoteLease?.programPeer?.name,
            chatStatus = if (pendingChat != null) "waiting" else "off")
        var setupStage="setup"
        try {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "REK Live", NotificationManager.IMPORTANCE_LOW))
            val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                (if (RecordingAudioMode.mic(audio)) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0) or
                (if (cameraAllowed || avatarCameraAllowed || track3DAllowed) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0)
            startForeground(NOTIFICATION, notification(), type)
            val id = ++generation
            val checker = object : ConnectChecker {
                private fun post(work: () -> Unit) {
                    handler.post { if (generation == id && !finishing && (stream != null || advancedStream != null)) work() }
                }
                override fun onConnectionStarted(url: String) = post {
                    state.update { it.copy(phase = "connecting") }
                    refresh()
                }
                override fun onConnectionSuccess() = post {
                    state.update { it.copy(phase = "live", startedAt = SystemClock.elapsedRealtime()) }
                    refresh()
                    if (browserConfig != null) startBrowser()
                    if (cameraConfig != null) startCamera()
                    if (avatarEnabled) startAvatar()
                    if (track3DAllowed && studioFaceTracker == null) {
                        try {
                            studioFaceTracker = LiveFaceMotion(this@RekLiveService,avatarCameraRotation).also { it.start() }
                        } catch(_: Exception) {
                            studioFaceTracker?.close(); studioFaceTracker=null
                            state.update { it.copy(studioTracking=false) }
                        }
                    }
                    if (remoteCameraRequested && remoteLease != null && state.value.remoteStatus == "waiting") startRemote()
                    if (programRequested && remoteLease != null && state.value.programStatus == "waiting") {
                        remoteLease?.host?.setProgramEnabled(true)
                        state.update { it.copy(programStatus = "enabled") }
                    }
                    if (state.value.chatStatus == "waiting") startChat()
                    if (programRequested && remoteLease?.remoteControls == true && !state.value.remoteControls) {
                        val lease = remoteLease
                        lease?.host?.setControls { command ->
                            handler.post {
                                if (!finishing && remoteLease === lease && lease.remoteControls &&
                                    state.value.remoteControls && state.value.phase == "live") {
                                    when (command) {
                                        "mute" -> setMuted(true)
                                        "unmute" -> setMuted(false)
                                        else -> LiveRemoteCommands.scene(command)?.let {
                                            applyScene(LiveRemoteCommands.savedSceneIntent(this@RekLiveService,it))
                                        }
                                    }
                                }
                            }
                        }
                        state.update { it.copy(remoteControls = true) }
                    }
                    if (remoteLease != null && !companionWatchStarted) {
                        companionWatchStarted = true
                        watchCompanionPeers()
                    }
                }
                override fun onConnectionFailed(reason: String) = post { finish("connection") }
                override fun onNewBitrate(bitrate: Long) = post { state.update { it.copy(bitrate = bitrate.coerceAtLeast(0)) } }
                override fun onDisconnect() = post { finish("disconnected") }
                override fun onAuthError() = post { finish("auth") }
                override fun onAuthSuccess() = Unit
            }
            if (advanced) {
                if (Build.VERSION.SDK_INT < 34 || ShizukuBridge.refresh() != ShizukuBridge.Status.READY) {
                    finish("shizuku_unavailable")
                    return START_NOT_STICKY
                }
                ShizukuBridge.bind()
                advancedExecutor.execute {
                    try {
                        val shell = ShizukuBridge.await(4000) ?: error("Shell unavailable")
                        if (finishing || generation != id) return@execute
                        acquiredShell = shell
                        val wantVoice = audio != "device"
                        val result = shell.start(MicCapture.sourceId(source) + if (pinnedMic) 3000 else 0,
                            48000, wantVoice, true)
                        val layout = ShellLiveLayout.parse(result, wantVoice, true)
                        if (layout == null) {
                            handler.post { if (!finishing) finish("shizuku_capture") }
                            return@execute
                        }
                        if (finishing || generation != id) return@execute
                        val processor = if (wantVoice) LiveVoiceProcessor(this, model, micGain, agc, gate, strength) else null
                        acquiredProcessor = processor
                        if (wantTracks) openTracks(localId,layout.voice,if (layout.internal) 1 else 0,layout.split)
                        val sourceAudio = ShellLiveAudio(shell, layout, processor, { phoneVolume.apply(state.value) }, { levels ->
                            state.update { current ->
                                if (!finishing && generation == id && current.busy) current.copy(
                                    peakDb = if (current.muted) null else levels.master,
                                    voicePeakDb = if (current.voiceMuted) null else levels.voice,
                                    voicePeakAt = SystemClock.elapsedRealtime(),
                                    gamePeakDb = if (current.gameMuted) null else levels.game,
                                    callPeakDb = if (current.callMuted) null else levels.call,
                                    clipping = levels.clipped && !current.muted) else current
                            }
                        }, {
                            handler.post { if (!finishing && generation == id) finish("shizuku_capture") }
                        }, { voice,game,call,cfg ->
                            isolated?.offerShell(voice,game,call,cfg.muted || cfg.voiceMuted,
                                cfg.muted || cfg.gameMuted,cfg.muted || cfg.callMuted)
                        }, { count -> studioAudio?.stereoSamples(count) }, mediaStereo=true)
                        advancedAudio = sourceAudio
                        // The audio source now owns the shared shell and model.
                        acquiredShell = null
                        acquiredProcessor = null
                        if (finishing || generation != id) return@execute
                        val projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, data)
                        advancedProjection = projection
                        val screen = ScreenSource(this, projection, object : MediaProjection.Callback() {
                            override fun onStop() {
                                handler.post { if (!finishing && generation == id) finish("projection") }
                            }
                            override fun onCapturedContentResize(width:Int,height:Int){capturedResize(width,height,id)}
                        })
                        val generic = GenericStream(this, checker, screen, sourceAudio)
                        advancedStream = generic
                        generic.getStreamClient().setLogs(false)
                        generic.getStreamClient().setReTries(0)
                        if (!offline && dest?.secure == true) generic.getStreamClient().addCertificates(arrayOf(LiveTlsTrust(dest.host)))
                        @Suppress("DEPRECATION")
                        val metrics = DisplayMetrics().also { getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(it) }
                        val (w, h) = VideoResolution.liveDimensions(metrics.widthPixels, metrics.heightPixels, size, format)
                        check(generic.prepareVideo(w, h, rate * 1_000_000, 30))
                        check(generic.prepareAudio(48000, true, 128_000))
                        if (finishing || generation != id) return@execute
                        installSceneFilter(generic.getGlInterface(), w, h)
                        state.update { it.copy(phase = "connecting", splitCall = layout.split) }
                        if (!offline) generic.startStream(checkNotNull(dest).publishUrl())
                        if (copy && !finishing) {
                            val file = File(RecordingTracksStore.dir(this), localId.toString() + "_rek.mp4")
                            localFile = file
                            generic.startRecord(file.absolutePath, RecordController.Listener { status ->
                                if(offline&&status==RecordController.Status.RECORDING)checker.onConnectionSuccess()
                            })
                            state.update { it.copy(localCopy = true) }
                        }
                        handler.post {
                            if (generation == id && !finishing) {
                                refresh()
                                handler.postDelayed({
                                    if (generation == id && state.value.phase == "connecting") finish("timeout")
                                }, 35_000)
                            }
                        }
                    } catch (_: Exception) {
                        handler.post { if (!finishing && generation == id) finish("shizuku_capture") }
                    } catch (_: LinkageError) {
                        handler.post { if (!finishing && generation == id) finish("shizuku_capture") }
                    }
                }
                return START_NOT_STICKY
            }
            val display = RtmpDisplay(this, true, checker)
            stream = display
            display.getStreamClient().setLogs(false)
            display.getStreamClient().setReTries(0)
            if (!offline && dest?.secure == true) display.getStreamClient().addCertificates(arrayOf(LiveTlsTrust(dest.host)))
            display.setIntentResult(Activity.RESULT_OK, data)
            display.setMediaProjectionCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    handler.post { if (generation == id && !finishing) finish("projection") }
                }
                override fun onCapturedContentResize(width:Int,height:Int){capturedResize(width,height,id)}
            })
            @Suppress("DEPRECATION")
            val metrics = DisplayMetrics().also { getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(it) }
            val (w, h) = VideoResolution.liveDimensions(metrics.widthPixels, metrics.heightPixels, size, format)
            setupStage="video_setup"
            check(display.prepareVideo(w, h, 30, rate * 1_000_000, 0, metrics.densityDpi))
            setupStage="audio_setup"
            val ring = LiveVoiceRing()
            val processor = if (RecordingAudioMode.mic(audio)) LiveVoiceProcessor(this, model, micGain, agc, gate, strength) else null
            if (audio == "mix") {
                val preferred = if (pinnedMic) runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                    .firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC } }.getOrNull() else null
                val input = LiveVoiceInput(checkNotNull(processor), source, ring, preferred) { issue ->
                    state.update { if (it.busy && it.audio == "mix") it.copy(micIssue = issue) else it }
                }
                voiceInput = input
                input.start()
            } else directVoice = processor
            // RootEncoder's DisplayBase supports video-only MP4 when prepareAudio is omitted.
            // Do not open an audio source or synthesize a microphone permission for silent capture.
            if(audio!="none") {
            display.setAudioMaxInputSize(if (audio == "mic") checkNotNull(processor).directSamples * 2 else 1920)
            val prepared = if (audio != "mic") display.prepareInternalAudio(128_000, 48000, true)
                else display.prepareAudio(MicCapture.sourceId(source), 128_000, 48000, false, false, false)
            check(prepared)
            if (wantTracks) openTracks(localId,audio != "device",if (audio != "mic") 2 else 0,false)
            display.setCustomAudioEffect(object : CustomAudioEffect() {
                private var lastMeter = 0L
                override fun process(pcmBuffer: ByteArray): ByteArray {
                    val settings = phoneVolume.apply(state.value)
                    val levels = if (audio == "mic") {
                        val voice = checkNotNull(processor).direct(pcmBuffer)
                        isolated?.offerMic(voice,pcmBuffer.size/2,settings.muted || settings.voiceMuted)
                        LiveAudioMix.mono(pcmBuffer, voice,
                            settings.voiceGain, settings.voiceMuted, settings.gain, settings.muted, studioAudio?.samples(pcmBuffer.size/2))
                    } else {
                        val voice = if (audio == "mix") ring.take(pcmBuffer.size / 4) else null
                        isolated?.offerPlayback(voice,pcmBuffer,settings.muted || settings.voiceMuted,
                            settings.muted || settings.gameMuted)
                        LiveAudioMix.mix(pcmBuffer, voice, settings.voiceGain, settings.voiceMuted,
                            settings.gameGain, settings.gameMuted, settings.gain, settings.muted, studioAudio?.stereoSamples(pcmBuffer.size/4), mediaStereo=true)
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastMeter >= 100) {
                        lastMeter = now
                        state.update { if (it.busy) it.copy(
                            peakDb = if (it.muted) null else levels.master,
                            voicePeakDb = if (it.voiceMuted) null else levels.voice,
                            voicePeakAt = now,
                            gamePeakDb = if (it.gameMuted) null else levels.game,
                            clipping = levels.clipped && !it.muted) else it }
                    }
                    return pcmBuffer
                }
            })
            }
            setupStage="record_setup"
            installSceneFilter(display.getGlInterface(), w, h)
            state.update { it.copy(phase = "connecting") }
            if (!offline) display.startStream(checkNotNull(dest).publishUrl())
            if (copy) {
                val dir = RecordingTracksStore.dir(this)
                val file = File(dir, localId.toString() + "_rek.mp4")
                localFile = file
                display.startRecord(file.absolutePath,RecordController.Listener { status ->
                    if(offline&&status==RecordController.Status.RECORDING)checker.onConnectionSuccess()
                })
                state.update { it.copy(localCopy = true) }
            }
            refresh()
            handler.postDelayed({
                if (generation == id && state.value.phase == "connecting") finish("timeout")
            }, 35_000)
        } catch (_: Exception) {
            finish(setupStage)
        } catch (_: LinkageError) {
            finish(setupStage)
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
            .setContentTitle(if (s.offline) "REK Studio" else "REK Live")
            .setContentText(if (s.offline) { if(s.phase=="live") t("Gravando MP4","Recording MP4") else t("Preparando gravação…","Preparing recording…") } else if (s.phase == "live") t("Transmitindo ao vivo", "Broadcasting live") else t("Conectando…", "Connecting…"))
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .addAction(0, t("Encerrar", "End"), stop).build()
    }

    private fun refresh() = getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification())

    private fun installSceneFilter(gl: GlInterface, width: Int, height: Int) {
        // Width and height are already in encoded orientation. RootEncoder 2.4.5
        // otherwise assumes rotation=0 is landscape and GenericStream rotates its input 270 degrees.
        (gl as? GlStreamInterface)?.let {
            it.autoHandleOrientation=false
            it.setIsPortrait(height>width)
        }
        gl.setRotation(0)
        gl.setStreamRotation(0)
        val filter = LiveSceneFilter({state.value.captureLayout},{captureContentSize},Build.VERSION.SDK_INT>=32)
        sceneFilter = filter
        sceneGl = gl
        // Both normal and Shizuku video paths use the same single overlay on GL.
        gl.setFilter(filter)
        if (avatarEnabled) {
            val layer = LiveVisualLayer(preserveAlpha = true)
            avatarLayer = layer
            gl.addFilter(layer)
        }
        if (cameraConfig != null) {
            val layer = LiveVisualLayer()
            cameraLayer = layer
            gl.addFilter(layer)
        }
        if (remoteCameraRequested && remoteLease != null) {
            val layer = LiveVisualLayer()
            remoteLayer = layer
            gl.addFilter(layer)
        }
        if (browserConfig != null) {
            val layer = LiveVisualLayer()
            browserLayer = layer
            gl.addFilter(layer)
        }
        studioSourceLayers = buildMap {
            avatarLayer?.let { put(StudioSource.AVATAR2D,it) }
            cameraLayer?.let { put(StudioSource.CAMERA,it) }
            remoteLayer?.let { put(StudioSource.REMOTE,it) }
            browserLayer?.let { put(StudioSource.WEB,it) }
        }
        // The same final compositor pass feeds the local preview and optional Companion.
        // No GPU readback takes place unless a visible subscriber requests frames.
        val monitor = LiveProgramMonitor(remoteLease?.host?.takeIf { programRequested })
        programFilter = monitor
        gl.addFilter(monitor)
        gl.setForceRender(true, 5)
        state.update { it.copy(sceneWidth = width, sceneHeight = height) }
    }

    private fun startChat() {
        if(finishing || chatSource!=null || state.value.offline) return
        val config=pendingChat ?: return
        pendingChat=null
        val id=++chatSerial
        if(programRequested) remoteLease?.host?.setChatEnabled(true)
        try {
            val source=config.source { snapshot ->
                handler.post {
                    if(!finishing && id==chatSerial) {
                        studioChat=if(snapshot.status=="active") snapshot.copy(messages=snapshot.messages.takeLast(30)) else CompanionChatSnapshot(snapshot.status)
                        if(programRequested) remoteLease?.host?.offerChat(studioChat)
                        state.update { it.copy(chatStatus=snapshot.status) }
                    }
                }
            }
            chatSource=source
            source.start()
        } catch(_:Exception) { stopChat("error") }
    }

    private fun stopChat(status: String) {
        chatSerial++
        chatSource?.close(); chatSource = null
        pendingChat=null
        studioChat=CompanionChatSnapshot(status)
        remoteLease?.chatConfig = null
        remoteLease?.host?.setChatEnabled(false)
        state.update { it.copy(chatStatus = status) }
    }

    private fun watchCompanionPeers() {
        if (finishing) return
        val lease = remoteLease ?: return
        val connected = lease.host.state.value.peers.filter { it.status == "connected" }.map { it.id }.toSet()
        val cameraId = lease.cameraPeer?.id
        val programId = lease.programPeer?.id
        if (remoteCameraRequested && cameraId !in connected) disconnectCompanionPeer(cameraId)
        if (programRequested && programId !in connected) disconnectCompanionPeer(programId)
        if (remoteLease != null) handler.postDelayed({ watchCompanionPeers() },1000)
    }

    /** Disconnect only this peer. If both roles share a device both stop;
     * another phone's independent role continues. */
    private fun disconnectCompanionPeer(id: String?) {
        val lease = remoteLease ?: return
        if (id == null) return
        if (remoteCameraRequested && lease.cameraPeer?.id == id) {
            remoteCameraRequested = false
            hideRemote("disconnected")
        }
        if (programRequested && lease.programPeer?.id == id) {
            lease.remoteControls = false
            lease.host.setControls(null)
            state.update { it.copy(remoteControls = false) }
            lease.host.setChatEnabled(false)
            programRequested = false
            programFilter?.stopCompanion()
            state.update { it.copy(programStatus = "disconnected") }
        }
        lease.host.revoke(id)
        if (!remoteCameraRequested && !programRequested) {
            lease.close()
            remoteLease = null
        }
    }

    private fun startRemote() {
        val lease = remoteLease ?: return
        val layer = remoteLayer ?: run {
            state.update { it.copy(remoteStatus = "unavailable") }; return
        }
        if (finishing || !remoteCameraRequested || lease.cameraPeer == null || state.value.phase != "live" || remoteSource != null) return
        val id = ++remoteSerial
        state.update { it.copy(remoteStatus = "waiting") }
        val binding = RemoteLayerBinding(layer,state.value.remotePlacement)
        remoteBinding = binding
        try {
            val source = CompanionLiveSource(lease,{ bitmap -> binding.submit(bitmap) },{ status ->
                handler.post {
                    if (!finishing && remoteSerial == id) {
                        state.update { it.copy(remoteStatus = status) }
                        if (status == "disconnected") disconnectCompanionPeer(lease.cameraPeer?.id)
                    }
                }
            },{ binding.blank() })
            remoteSource = source
            source.start()
        } catch (_: Exception) { hideRemote("unavailable") }
    }

    private fun hideRemote(status: String) {
        remoteSerial++
        remoteBinding?.close(); remoteBinding = null
        remoteSource?.close(); remoteSource = null
        remoteLayer?.hide()
        state.update { it.copy(remoteStatus = status) }
    }

    private fun startAvatar() {
        if (finishing || !avatarEnabled || state.value.phase != "live" || avatarSource != null) return
        val layer = avatarLayer ?: run { state.update { it.copy(avatarStatus = "error") }; return }
        val id = ++avatarSerial
        val layerId = layer.begin(state.value.avatarConfig.placement)
        state.update { it.copy(avatarStatus = "loading", avatarTalking = false,
            avatarTracking = if (avatarCameraAllowed) "searching" else if (it.avatarConfig.tracking) "unavailable" else "off") }
        var tracker: LiveFaceMotion? = null
        try {
            if (avatarCameraAllowed && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
                tracker = runCatching { LiveFaceMotion(this,avatarCameraRotation) }.getOrNull()
            val source = LiveAvatarSource(this, { state.value }, { bitmap, talking ->
                layer.submit(bitmap,layerId)
                handler.post {
                    if (!finishing && avatarSerial == id) state.update { it.copy(avatarTalking = talking) }
                }
            }, {
                handler.post { if (!finishing && avatarSerial == id) hideAvatar("error") }
            }, tracker, { tracking ->
                handler.post { if (!finishing && avatarSerial == id) state.update { it.copy(avatarTracking = tracking) } }
            })
            avatarSource = source
            source.start()
        } catch (_: Exception) { tracker?.close(); hideAvatar("error"); return }
        val deadline = SystemClock.elapsedRealtime() + 8000
        fun checkFrame() {
            if (finishing || avatarSerial != id) return
            if (layer.hasFrame(layerId)) state.update { it.copy(avatarStatus = "active") }
            else if (SystemClock.elapsedRealtime() >= deadline) hideAvatar("error")
            else handler.postDelayed({ checkFrame() },100)
        }
        handler.postDelayed({ checkFrame() },100)
    }

    private fun hideAvatar(status: String) {
        avatarSerial++
        avatarLayer?.hide()
        val source = avatarSource
        avatarSource = null
        runCatching { source?.close() }
        state.update { it.copy(avatarStatus = status, avatarTalking = false, avatarTracking = "off") }
    }

    /** Opt-in video-only camera, independent of the Activity and the audio pipeline. */
    private fun startCamera() {
        val config = cameraConfig ?: return
        val layer = cameraLayer ?: run {
            state.update { it.copy(cameraStatus = "error") }
            return
        }
        if (finishing || state.value.phase != "live" || cameraSource != null) return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            state.update { it.copy(cameraStatus = "error") }
            return
        }
        val id = ++cameraSerial
        val layerId = layer.begin(state.value.cameraPlacement)
        state.update { it.copy(cameraStatus = "loading") }
        try {
            val source = LiveCameraSource(this, config, { bitmap ->
                layer.submit(bitmap, layerId)
            }, {
                if (!finishing && cameraSerial == id) hideCamera("error")
            })
            cameraSource = source
            source.start()
        } catch (_: Exception) {
            hideCamera("error")
            return
        }
        val deadline = SystemClock.elapsedRealtime() + 12_000
        fun checkFrame() {
            if (finishing || cameraSerial != id) return
            if (layer.hasFrame(layerId)) {
                state.update { it.copy(cameraStatus = "active") }
            } else if (SystemClock.elapsedRealtime() >= deadline) {
                hideCamera("error")
            } else handler.postDelayed({ checkFrame() }, 150)
        }
        handler.postDelayed({ checkFrame() }, 150)
    }

    private fun hideCamera(status: String) {
        cameraSerial++
        cameraLayer?.hide()
        val source = cameraSource
        cameraSource = null
        runCatching { source?.close() }
        state.update { it.copy(cameraStatus = status) }
    }

    /** Only the live service owns the widget, independent of the Activity lifecycle. */
    private fun startBrowser() {
        val config = browserConfig ?: return
        val layer = browserLayer ?: run {
            state.update { it.copy(browserStatus = "error") }
            return
        }
        if (finishing || state.value.phase != "live" || browserSource != null) return
        val id = ++browserSerial
        val layerId = layer.begin(state.value.browserPlacement)
        state.update { it.copy(browserStatus = "loading") }
        val source = LiveBrowserSource(this, config, { bitmap ->
            layer.submit(bitmap, layerId)
        }, {
            if (!finishing && browserSerial == id) hideBrowser("error")
        })
        browserSource = source
        source.start()
        val deadline = SystemClock.elapsedRealtime() + 30_000
        fun checkFrame() {
            if (finishing || browserSerial != id) return
            if (layer.hasFrame(layerId)) {
                state.update { it.copy(browserStatus = "active") }
            } else if (SystemClock.elapsedRealtime() >= deadline) {
                hideBrowser("error")
            } else handler.postDelayed({ checkFrame() }, 200)
        }
        handler.postDelayed({ checkFrame() }, 200)
    }

    private fun hideBrowser(status: String) {
        browserSerial++
        browserLayer?.hide()
        val source = browserSource
        browserSource = null
        runCatching { source?.close() }
        state.update { it.copy(browserStatus = status) }
    }

    private fun stopStudioScene() {
        synchronized(studioLock) {
            studioWorker?.interrupt()
            studioWorker = null
            studioAudio = null
        }
    }

    private fun applyStudioScene(sceneId: String?,requested: LiveTransition=LiveTransition.CUT,durationMs:Int=400) {
        val transition=requested
        val duration=transition.duration(durationMs)
        if (sceneId == null || !validStudioId(sceneId)) return
        if(transition==LiveTransition.STINGER&&!LiveStingerAssets.studioExists(this,sceneId)){
            state.update { it.copy(sceneIssue=true) }
            return
        }
        val current = state.value
        val filter = sceneFilter ?: return
        if (current.scenePending || current.sceneWidth <= 0 || current.sceneHeight <= 0) return
        stopStudioScene()
        val serial = ++sceneSerial
        val id = generation
        val (w,h) = LiveSceneRenderer.textureSize(current.sceneWidth,current.sceneHeight)
        state.update { it.copy(scenePending=true,sceneIssue=false) }
        fun failed() {
            handler.post {
                if (!finishing && generation==id && sceneSerial==serial) {
                    state.update { it.copy(scenePending=false,sceneIssue=true) }
                    sceneGl?.setForceRender(true,5)
                }
            }
        }
        val worker = Thread({
            var unsubmittedClip:LiveStingerClip?=null
            try {
                val scene = StudioProjects.load(this).firstOrNull { it.id==sceneId } ?: error("Scene missing")
                if(transition==LiveTransition.STINGER)unsubmittedClip=LiveStingerAssets.loadStudio(this,sceneId,w,h)
                val firstDuration=unsubmittedClip?.durationMs ?: duration
                StudioMediaRenderer(this,scene,RekLiveService::drawStudioSource).use { renderer ->
                    val tracks=StudioAudioDecode.prepare(this,scene)
                    var started=android.os.SystemClock.elapsedRealtime()
                    val latch=java.util.concurrent.CountDownLatch(1)
                    var first=true
                    do {
                        if (studioWorker !== Thread.currentThread()) break
                        val frame=renderer.render(w,h,if (first) 0L else android.os.SystemClock.elapsedRealtime()-started)
                        val firstFrame=first
                        val accepted=synchronized(studioLock) {
                            if (studioWorker!==Thread.currentThread()) { frame.recycle(); false }
                            else {
                                if(firstFrame&&firstDuration>0)handler.post {
                                    if(!finishing&&generation==id&&sceneSerial==serial)sceneGl?.setForceRender(true,20)
                                }
                                val clip=if(firstFrame)unsubmittedClip else null
                                val submitted=filter.submit(frame,if(firstFrame)transition else LiveTransition.CUT,if(firstFrame)firstDuration else 0,clip) {
                                if (firstFrame) {
                                    if (!finishing && generation==id && sceneSerial==serial) studioSourceLayers.values.forEach { it.setStudioComposition(scene.unified) }
                                    handler.post {
                                        if (!finishing && generation==id && sceneSerial==serial) {
                                            state.update { it.copy(scene=LiveSceneKind.GAMEPLAY.name,studioSceneId=scene.id,studioSceneName=scene.name,scenePending=false,sceneIssue=false) }
                                            sceneGl?.setForceRender(true,if(renderer.animated) 12 else 5)
                                        }
                                    }
                                    latch.countDown()
                                }
                            }
                                if(firstFrame)unsubmittedClip=null // filter owns submitted or rejected clips
                                submitted
                            }
                        }
                        if (!accepted) {
                            if (studioWorker===Thread.currentThread()) failed()
                            break
                        }
                        if (first && !latch.await(5000L+firstDuration,java.util.concurrent.TimeUnit.MILLISECONDS)) { failed(); break }
                        if (first) synchronized(studioLock) {
                            if (studioWorker===Thread.currentThread()) {
                                val now=android.os.SystemClock.elapsedRealtimeNanos()
                                started=now/1_000_000L
                                studioAudio=StudioAudioBank(tracks,now)
                            }
                        }
                        first=false
                        if (!renderer.animated) break
                        Thread.sleep(125L)
                    } while(!Thread.currentThread().isInterrupted)
                }
            } catch (_: InterruptedException) {
                // Scene switch / stream stop.
            } catch (_: Exception) {
                if (studioWorker===Thread.currentThread()) { studioAudio=null; failed() }
            } finally {
                unsubmittedClip?.close()
                synchronized(studioLock) { if (studioWorker===Thread.currentThread()) studioWorker=null }
            }
        },"REK studio composition")
        synchronized(studioLock) { studioWorker=worker; worker.start() }
    }

    private fun applyScene(intent: Intent) {
        val current = state.value
        val filter = sceneFilter ?: return
        if (current.sceneWidth <= 0 || current.sceneHeight <= 0 || current.scenePending) return
        stopStudioScene()
        val spec = LiveSceneSpec(
            LiveSceneKind.from(intent.getStringExtra("scene")),
            intent.getStringExtra("sceneTitle").orEmpty(),
            intent.getStringExtra("sceneSubtitle").orEmpty(),
            intent.getBooleanExtra("sceneTop", false),
            intent.getBooleanExtra("sceneFrame", false),
            intent.getStringExtra("sceneAccent") ?: "red",
            intent.getBooleanExtra("sceneImage", false),
            intent.getFloatExtra("sceneImageX", 50f), intent.getFloatExtra("sceneImageY", 50f),
            intent.getFloatExtra("sceneImageSize", 40f), intent.getFloatExtra("sceneImageOpacity", 100f)
        ).sanitized()
        val transition = LiveTransition.from(intent.getStringExtra("sceneTransition"))
        val requestedDuration = transition.duration(intent.getIntExtra("sceneDuration", 400))
        val id = generation
        val serial = ++sceneSerial
        val (w,h) = LiveSceneRenderer.textureSize(current.sceneWidth,current.sceneHeight)
        state.update { it.copy(scenePending = true,sceneIssue = false) }

        fun failScene() {
            if (!finishing && generation == id && sceneSerial == serial) {
                sceneGl?.setForceRender(true,5)
                state.update { it.copy(scenePending = false,sceneIssue = true) }
            }
        }
        fun submit(bitmap: android.graphics.Bitmap,clip: LiveStingerClip?) {
            if (finishing || generation != id || sceneSerial != serial || !state.value.scenePending) {
                bitmap.recycle(); clip?.close(); return
            }
            val duration = clip?.durationMs ?: requestedDuration
            try {
                if (duration > 0) sceneGl?.setForceRender(true,20)
                val accepted = filter.submit(bitmap,transition,duration,clip) {
                    handler.post {
                        if (!finishing && generation == id && sceneSerial == serial) {
                            sceneGl?.setForceRender(true,5)
                            studioSourceLayers.values.forEach { it.setStudioComposition(false) }
                            state.update { it.copy(scene = spec.kind.name,studioSceneId=null,studioSceneName=null,scenePending = false,sceneIssue = false) }
                        }
                    }
                }
                if (!accepted) failScene()
                else handler.postDelayed({
                    if (state.value.scenePending) failScene()
                },3500L+duration)
            } catch (_: Exception) {
                if (!bitmap.isRecycled) bitmap.recycle()
                clip?.close()
                failScene()
            }
        }
        fun render(): android.graphics.Bitmap {
            val image = if (spec.imageEnabled) checkNotNull(LiveSceneAssets.load(this,spec.kind)) else null
            return try { LiveSceneRenderer.render(spec,w,h,image) } finally { image?.recycle() }
        }
        if (transition == LiveTransition.STINGER) {
            // Decode only the bounded preprocessed frames, away from capture and GL threads.
            Thread({
                var clip: LiveStingerClip? = null
                var bitmap: android.graphics.Bitmap? = null
                try {
                    val loaded = LiveStingerAssets.load(this,spec.kind,w,h)
                    clip = loaded
                    val rendered = render()
                    bitmap = rendered
                    if (!handler.post { submit(rendered,loaded) }) {
                        rendered.recycle(); loaded.close()
                    }
                } catch (_: Exception) {
                    bitmap?.recycle(); clip?.close()
                    handler.post { failScene() }
                }
            },"REK stinger preparation").start()
            handler.postDelayed({ if (state.value.scenePending) failScene() },15000L)
        } else try { submit(render(),null) } catch (_: Exception) { failScene() }
    }

    private fun finish(error: String?) {
        if (finishing) return
        finishing = true
        stopStudioScene()
        studioSourceLayers = emptyMap()
        studioFaceTracker?.close(); studioFaceTracker=null
        generation++
        stopChat("off")
        programFilter?.stopPreview()
        programRequested = false
        remoteCameraRequested = false
        hideRemote("off")
        remoteLease?.close(); remoteLease = null
        remoteLayer?.closePending()
        hideAvatar("off")
        avatarEnabled = false
        avatarCameraAllowed = false
        avatarLayer?.closePending()
        hideCamera("off")
        cameraConfig = null
        cameraLayer?.closePending()
        hideBrowser("off")
        browserConfig = null
        browserLayer?.closePending()
        sceneFilter?.closePending()
        sceneGl = null
        val s = state.value
        state.value = s.copy(phase = "stopping")
        if (advanced) {
            // Serialized with setup: do not return to idle until the shell capture is stopped.
            advancedExecutor.execute {
                val generic = advancedStream
                advancedStream = null
                sceneFilter?.closePending()
                sceneFilter = null
                programFilter = null
                remoteLayer?.closePending()
                remoteLayer = null
                avatarLayer?.closePending()
                avatarLayer = null
                cameraLayer?.closePending()
                cameraLayer = null
                browserLayer?.closePending()
                browserLayer = null
                runCatching { if (generic?.isRecording == true) generic.stopRecord() }
                runCatching { generic?.release() }
                runCatching { advancedProjection?.stop() }
                advancedProjection = null
                advancedAudio?.let { audio ->
                    audio.stop()
                    runCatching { audio.awaitReleased() }
                }
                advancedAudio = null
                runCatching { acquiredShell?.stop() }
                acquiredShell = null
                runCatching { acquiredProcessor?.close() }
                acquiredProcessor = null
                val valid = finalizeLocalCopy()
                val tracks = finalizeTracks()
                handler.post { completeFinish(error, valid,tracks) }
                advancedExecutor.shutdown()
            }
            return
        }
        val display = stream
        stream = null
        sceneFilter = null
        programFilter = null
        remoteLayer = null
        avatarLayer = null
        cameraLayer = null
        browserLayer = null
        val wasRecording = display?.isRecording() == true
        runCatching { if (wasRecording) display?.stopRecord() }
        if (!s.offline || !wasRecording) runCatching { display?.stopStream() }
        voiceInput?.stop()
        voiceInput = null
        runCatching { directVoice?.close() }
        directVoice = null
        val valid = finalizeLocalCopy()
        val tracks = finalizeTracks()
        completeFinish(error,valid,tracks)
    }

    private fun openTracks(id: Long,voice: Boolean,gameChannels: Int,call: Boolean) {
        try {
            isolated = LiveTrackWriter(File(RecordingTracksStore.dir(this),"live_tracks"),id,voice,gameChannels,call) {
                state.update { it.copy(tracksStatus = "error") }
            }
            state.update { if (it.tracksStatus == "error") it else it.copy(tracksStatus = "recording") }
        } catch (_: Exception) { state.update { it.copy(tracksStatus = "error") } }
    }

    private fun finalizeTracks(): String {
        val tracks = isolated ?: return state.value.tracksStatus
        isolated = null
        return if (tracks.finish()) "saved" else "error"
    }

    private fun finalizeLocalCopy(): Boolean {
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
        return valid
    }

    private fun completeFinish(error: String?, valid: Boolean,tracks: String = "off") {
        val offline=state.value.offline
        state.value = LiveStatus(if (error == null) "idle" else "error", message = error ?: if (valid) "saved" else null,
            tracksStatus = tracks,offline=offline)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (sessionStarted && !finishing) finish("disconnected")
        // Advanced teardown may still need its completion callback. Delayed timeouts
        // are invalidated by the generation counter.
        if (!advanced) handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
