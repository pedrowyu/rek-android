package com.poise.android.rek

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.activity.result.IntentSenderRequest
import android.provider.MediaStore
import android.widget.MediaController
import android.widget.VideoView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.poise.android.R
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread

class RekActivity : ComponentActivity() {
    private val updater by lazy { RekUpdater(this) }
    private val liveDraft = LiveStudioDraft()
    private val recordStudioDraft = LiveStudioDraft()
    private var studioRecording by mutableStateOf(false)
    private var accessibilityEnabled by mutableStateOf(false)
    private var accessibilityConsent by mutableStateOf(false)
    private var screen by mutableStateOf(true)
    // The two recording engines share capture choices without enabling an unwanted input.
    private var micEnabled: Boolean
        get() = RecordingAudioMode.mic(recordStudioDraft.audio.value)
        set(value) { recordStudioDraft.audio.value = RecordingAudioMode.from(value,playbackEnabled) }
    private var floating by mutableStateOf(false)
    private var floatingHidden by mutableStateOf(false)
    private var codec by mutableStateOf("H264")
    private var playbackEnabled: Boolean
        get() = RecordingAudioMode.device(recordStudioDraft.audio.value)
        set(value) { recordStudioDraft.audio.value = RecordingAudioMode.from(micEnabled,value) }

    private var resolution by mutableStateOf(1080)
    private var fps by mutableStateOf(30)
    private var bitrate by mutableStateOf(8)
    private var voiceMix by recordStudioDraft.voiceMix
    private var callMix by recordStudioDraft.callMix
    private var gameMix by recordStudioDraft.gameMix
    private var masterMix by recordStudioDraft.masterMix
    private var duck by mutableStateOf(6f)
    private var autoBalance by mutableStateOf(true)
    private var controlMode by recordStudioDraft.controlMode
    private var echoReduce by mutableStateOf(false)
    private var micNoFx by mutableStateOf(false)
    private var micPriority by recordStudioDraft.micPriority
    private var source by recordStudioDraft.micSource
    private var gain by recordStudioDraft.micGain
    private var agc by recordStudioDraft.micAgc
    private var model by recordStudioDraft.model
    private var gateMode by recordStudioDraft.micGate
    private var denoiseIntensity by recordStudioDraft.micDenoise
    private var monitorEnabled by mutableStateOf(false)
    private var monitorVolume by mutableStateOf(0.5f)
    private var autoGallery by mutableStateOf(true)
    private var useShizuku by recordStudioDraft.shellRequested
    private var permissionError by mutableStateOf("")
    private var gallerySaving by mutableStateOf(false)
    private var galleryVersion by mutableIntStateOf(0)
    private var pendingLive by mutableStateOf<LiveRequest?>(null)
    private var pendingCompanionToken: String? = null
    private fun discardPendingCompanion() {
        CompanionLiveHandoff.discard(pendingCompanionToken)
        pendingCompanionToken = null
    }
    private val liveProjection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val request = pendingLive
        val audioDraft = if (request?.offline == true) recordStudioDraft else liveDraft
        pendingLive = null
        val companionToken = pendingCompanionToken
        pendingCompanionToken = null
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null && request != null &&
            !MicService.state.value.active && !MicService.state.value.finalizing && !RekLiveService.state.value.busy) {
            val chatToken = StudioChatHandoff.offer(request.chat.takeUnless { request.offline })
            try {
                RekLiveService.state.value = LiveStatus("starting", offline = request.offline)
                ContextCompat.startForegroundService(this, Intent(this, RekLiveService::class.java).setAction(RekLiveService.START)
                    .putExtra("projection", data).putExtra("endpoint", request.endpoint).putExtra("key", request.key)
                    .putExtra("offline", request.offline)
                    .putExtra("remoteToken", companionToken).putExtra("chatToken",chatToken)
                    .putExtra("remoteRequested", request.remotePeer != null)
                    .putExtra("programRequested", request.programPeer != null)
                    .putExtra("remoteX",request.remotePlacement.x).putExtra("remoteY",request.remotePlacement.y)
                    .putExtra("remoteSize",request.remotePlacement.size).putExtra("remoteOpacity",request.remotePlacement.opacity)
                    .putExtra("audio", request.audio).putExtra("resolution", request.resolution).putExtra("format", request.format)
                    .putExtra("captureLayout",request.captureLayout.encode())
                    .putExtra("model", request.model).putExtra("micSource", audioDraft.micSource.value).putExtra("micGain", audioDraft.micGain.value)
                    .putExtra("agc", audioDraft.micAgc.value).putExtra("gate", audioDraft.micGate.value).putExtra("denoiseIntensity", audioDraft.micDenoise.value)
                    .putExtra("voiceMix", audioDraft.voiceMix.value).putExtra("gameMix", audioDraft.gameMix.value).putExtra("masterMix", audioDraft.masterMix.value)
                    .putExtra("shizuku", request.shizuku).putExtra("micPriority", audioDraft.micPriority.value).putExtra("callMix", audioDraft.callMix.value)
                    .putExtra("controlMode", audioDraft.controlMode.value)
                    .putExtra("avatar", request.avatar != null)
                    .putExtra("avatarX", request.avatar?.placement?.x ?: 0f).putExtra("avatarY", request.avatar?.placement?.y ?: 100f)
                    .putExtra("avatarSize", request.avatar?.placement?.size ?: 28f).putExtra("avatarOpacity", request.avatar?.placement?.opacity ?: 100f)
                    .putExtra("avatarThreshold", request.avatar?.thresholdDb ?: -38f).putExtra("avatarHold", request.avatar?.holdMs ?: 220)
                    .putExtra("avatarTracking", request.avatar?.tracking ?: false)
                    .putExtra("track3D",request.track3D)
                    .putExtra("avatarMotionStrength", request.avatar?.motionStrength ?: .7f)
                    .putExtra("facecam", request.camera != null)
                    .putExtra("cameraFront", request.camera?.front ?: true).putExtra("cameraMirror", request.camera?.mirror ?: true)
                    .putExtra("cameraX", request.camera?.placement?.x ?: 100f).putExtra("cameraY", request.camera?.placement?.y ?: 100f)
                    .putExtra("cameraSize", request.camera?.placement?.size ?: 28f).putExtra("cameraOpacity", request.camera?.placement?.opacity ?: 100f)
                    .putExtra("browserUrl", request.browser?.url)
                    .putExtra("browserX", request.browser?.x ?: 100f).putExtra("browserY", request.browser?.y ?: 0f)
                    .putExtra("browserSize", request.browser?.size ?: 40f).putExtra("browserGreen", request.browser?.keyGreen ?: false)
                    .putExtra("browserOpacity", request.browser?.opacity ?: 100f)
                    .putExtra("bitrate", request.bitrate).putExtra("copy", request.localCopy)
                    .putExtra("isolatedTracks",request.isolatedTracks))
            } catch (_: Exception) {
                StudioChatHandoff.discard(chatToken)
                CompanionLiveHandoff.discard(companionToken)
                RekLiveService.state.value = LiveStatus("error", message = "setup",offline=request.offline)
            }
        } else {
            CompanionLiveHandoff.discard(companionToken)
            if(request!=null&&!RekLiveService.state.value.busy)RekLiveService.state.value = LiveStatus("error", message = "projection",offline=request.offline)
        }
    }
    private val livePermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val request=pendingLive
        if(request!=null) {
            val audioDenied=RecordingAudioMode.needsAudioPermission(request.audio)&&ContextCompat.checkSelfPermission(this,Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED
            val cameraDenied=(request.camera!=null||request.avatar?.tracking==true||request.track3D)&&ContextCompat.checkSelfPermission(this,Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED
            // POST_NOTIFICATIONS is optional for an Android foreground service.
            if(!audioDenied&&!cameraDenied) requestLiveProjection()
            else {
                pendingLive=null
                discardPendingCompanion()
                RekLiveService.state.value=LiveStatus("error",message=if(audioDenied)"permission_audio" else "permission_camera",offline=request.offline)
            }
        }
    }
    private val deleteRequest = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { galleryVersion++ }
    private val videoPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { galleryVersion++ }
    private val pt get() = Locale.getDefault().language == "pt"
    private fun t(a: String, b: String) = if (pt) a else b

    private val projectionPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) launchCapture(result.data)
        else permissionError = t("Captura de tela cancelada.", "Screen capture cancelled.")
    }
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) begin() else permissionError = t("Permissão de microfone negada.", "Microphone permission denied.")
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) requestMic() else permissionError = t("Permita notificações para gravar.", "Allow notifications to record.")
    }

    override fun onResume() {
        super.onResume()
        StudioProgramPreview.setForeground(true)
        accessibilityEnabled = RekControlAccessibilityService.isEnabled(this)
        ShizukuBridge.refresh()
        updater.check(false)
    }
    private val companionWorkspace = CompanionWorkspace()
    override fun onPause() { StudioProgramPreview.setForeground(false); companionWorkspace.close(); super.onPause(); saveSettings() }
    override fun onDestroy() {
        discardPendingCompanion()
        companionWorkspace.close()
        super.onDestroy()
    }
    private val prefs get() = getSharedPreferences("rek_settings", MODE_PRIVATE)
    private fun loadSettings() {
        val p = prefs
        screen = p.getBoolean("screen", true); floating = p.getBoolean("floating", false); floatingHidden = p.getBoolean("floatingHidden", false)
        codec = p.getString("codec", "H264")?.takeIf { it in listOf("H264", "H265") } ?: "H264"
        recordStudioDraft.audio.value = RecordingAudioMode.from(p.getBoolean("mic", true),p.getBoolean("playback", true))
        resolution = p.getInt("resolution", 1080).takeIf { it in listOf(480, 720, 1080, 1440) } ?: 1080
        fps = p.getInt("fps", 30).takeIf { it in listOf(24, 30, 60) } ?: 30
        bitrate = p.getInt("bitrate", 8).coerceIn(2, 24)
        voiceMix = p.getFloat("voiceMix", 1f).coerceIn(0f, 1.5f); callMix = p.getFloat("callMix", 0.65f).coerceIn(0f, 1.5f); gameMix = p.getFloat("gameMix", 0.65f).coerceIn(0f, 1.5f)
        masterMix = p.getFloat("masterMix", 1f).coerceIn(0f, 1.5f)
        duck = p.getFloat("duck", 6f).coerceIn(0f, 12f)
        autoBalance = p.getBoolean("autoBalance", true)
        echoReduce = false // 2.0: opcao removida da aba
        micNoFx = false // beta15 experimental worsened call; beta16 dual replaces it
        micPriority = runCatching { p.getString("micPriority", "SOLO") }.getOrDefault("SOLO")?.takeIf { it in listOf("SOLO","CALL") } ?: "SOLO" // beta17: saved AUTO -> Solo
        controlMode = LiveVolumeControl.mode(p.getString("controlMode", null) ?: if (p.getBoolean("followMediaVolume", false)) "ADVANCED" else "MIX")
        source = p.getString("source", "MIC")?.takeIf { it in MicSources.ALL } ?: "MIC"
        gain = p.getFloat("gain", 12f).coerceIn(0f, 30f); agc = p.getBoolean("agc", true)
        model = p.getString("model", "Off")?.takeIf { it in listOf("Off", "DF3", "GTCRN") } ?: "Off"
        gateMode = p.getString("gateMode", "STANDARD")?.takeIf { it in listOf("OFF", "LIGHT", "STANDARD", "STRONG") } ?: "STANDARD"
        // beta8 crash guard: never let a prefs type mismatch kill startup
        denoiseIntensity = runCatching { p.getFloat("denoiseIntensity", 100f) }.getOrDefault(100f).let { if (it.isFinite()) it.coerceIn(0f, 100f) else 100f }
        monitorEnabled = false // beta9: monitoring never auto-starts; Pedro enables it in settings
        monitorVolume = runCatching { p.getFloat("monitorVolume", 0.5f) }.getOrDefault(0.5f).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0.5f }
        autoGallery = p.getBoolean("autoGallery", true)
        useShizuku = p.getBoolean("shizuku", false)
        liveDraft.micPriority.value = runCatching { p.getString("live.micPriority", "SOLO") ?: "SOLO" }.getOrDefault("SOLO")
        liveDraft.micSource.value = runCatching { p.getString("live.micSource", "MIC") ?: "MIC" }.getOrDefault("MIC")
        liveDraft.micGain.value = runCatching { p.getFloat("live.micGain", 12f) }.getOrDefault(12f)
        liveDraft.micAgc.value = runCatching { p.getBoolean("live.micAgc", true) }.getOrDefault(true)
        liveDraft.micGate.value = runCatching { p.getString("live.micGate", "STANDARD") ?: "STANDARD" }.getOrDefault("STANDARD")
        liveDraft.micDenoise.value = runCatching { p.getFloat("live.micDenoise", 100f) }.getOrDefault(100f)
        liveDraft.voiceMix.value = runCatching { p.getFloat("live.voiceMix", 1f) }.getOrDefault(1f)
        liveDraft.callMix.value = runCatching { p.getFloat("live.callMix", .65f) }.getOrDefault(.65f)
        liveDraft.gameMix.value = runCatching { p.getFloat("live.gameMix", .65f) }.getOrDefault(.65f)
        liveDraft.masterMix.value = runCatching { p.getFloat("live.masterMix", 1f) }.getOrDefault(1f)
        liveDraft.model.value = runCatching { p.getString("live.model", "Off") ?: "Off" }.getOrDefault("Off").takeIf { it in setOf("Off","DF3","GTCRN") } ?: "Off"
        liveDraft.controlMode.value = LiveVolumeControl.mode(runCatching { p.getString("live.controlMode", "MIX") }.getOrNull())
        liveDraft.profile.value = runCatching { LiveProfile.valueOf(p.getString("live.profile", "CUSTOM") ?: "CUSTOM") }.getOrDefault(LiveProfile.CUSTOM)
        liveDraft.audio.value = runCatching { p.getString("live.audio", "mix") }.getOrNull()?.takeIf { it in setOf("mix","mic","device") } ?: "mix"
        liveDraft.shellRequested.value = runCatching { p.getBoolean("live.shizuku", false) }.getOrDefault(false)
        liveDraft.resolution.intValue = runCatching { p.getInt("live.resolution", 720) }.getOrDefault(720).takeIf { it in setOf(480,720,1080) } ?: 720
        liveDraft.bitrate.intValue = runCatching { p.getInt("live.bitrate", 4) }.getOrDefault(4).coerceIn(2,liveDraft.profile.value.maxBitrate)
        liveDraft.format.value = VideoResolution.liveFormat(runCatching { p.getString("live.format", "AUTO") }.getOrNull())
        liveDraft.captureLayout.value=StudioCaptureLayout.read(runCatching{p.getString("live.captureLayout",null)}.getOrNull())
        liveDraft.localCopy.value = runCatching { p.getBoolean("live.localCopy", false) }.getOrDefault(false)
        liveDraft.isolatedTracks.value = liveDraft.localCopy.value && runCatching { p.getBoolean("live.isolatedTracks", false) }.getOrDefault(false)
        // Classic preferences are canonical; do not overwrite the shared mode with an old Studio value.
        recordStudioDraft.resolution.intValue = runCatching { p.getInt("studioRecord.resolution", 720) }.getOrDefault(720).takeIf { it in setOf(480,720,1080) } ?: 720
        recordStudioDraft.format.value = VideoResolution.liveFormat(runCatching { p.getString("studioRecord.format", "AUTO") }.getOrNull())
        recordStudioDraft.captureLayout.value=StudioCaptureLayout.read(runCatching{p.getString("studioRecord.captureLayout",null)}.getOrNull())
        recordStudioDraft.bitrate.intValue = runCatching { p.getInt("studioRecord.bitrate",4) }.getOrDefault(4).coerceIn(2,8)
        recordStudioDraft.localCopy.value = true
        recordStudioDraft.isolatedTracks.value = runCatching { p.getBoolean("studioRecord.isolatedTracks",false) }.getOrDefault(false)
    }
    private fun saveSettings() {
        prefs.edit().putBoolean("screen", screen).putBoolean("mic", micEnabled).putBoolean("floating", floating).putBoolean("floatingHidden", floatingHidden)
            .putString("codec", codec).putBoolean("playback", playbackEnabled).putInt("resolution", resolution).putInt("fps", fps)
            .putInt("bitrate", bitrate).putFloat("voiceMix", voiceMix).putFloat("callMix", callMix).putFloat("gameMix", gameMix).putFloat("masterMix", masterMix).putFloat("duck", duck).putBoolean("autoBalance", autoBalance).putString("controlMode", controlMode).putBoolean("echoReduce", echoReduce).putBoolean("micNoFx", micNoFx).putString("micPriority", micPriority)
            .putString("source", source).putFloat("gain", gain).putBoolean("agc", agc).putString("model", model).putString("gateMode", gateMode).putFloat("denoiseIntensity", denoiseIntensity).putBoolean("monitorEnabled", monitorEnabled).putFloat("monitorVolume", monitorVolume)
            .putBoolean("autoGallery", autoGallery).putBoolean("shizuku", useShizuku)
            .putString("live.micPriority", liveDraft.micPriority.value)
            .putString("live.micSource", liveDraft.micSource.value)
            .putFloat("live.micGain", liveDraft.micGain.value)
            .putBoolean("live.micAgc", liveDraft.micAgc.value)
            .putString("live.micGate", liveDraft.micGate.value)
            .putFloat("live.micDenoise", liveDraft.micDenoise.value)
            .putFloat("live.voiceMix", liveDraft.voiceMix.value)
            .putFloat("live.callMix", liveDraft.callMix.value)
            .putFloat("live.gameMix", liveDraft.gameMix.value)
            .putFloat("live.masterMix", liveDraft.masterMix.value)
            .putString("live.model", liveDraft.model.value)
            .putString("live.controlMode", liveDraft.controlMode.value)
            .putString("live.profile", liveDraft.profile.value.name).putString("live.audio", liveDraft.audio.value)
            .putBoolean("live.shizuku", liveDraft.shellRequested.value)
            .putInt("live.resolution", liveDraft.resolution.intValue).putInt("live.bitrate", liveDraft.bitrate.intValue)
            .putString("live.format", liveDraft.format.value)
            .putString("live.captureLayout",liveDraft.captureLayout.value.encode())
            .putBoolean("live.localCopy", liveDraft.localCopy.value).putBoolean("live.isolatedTracks", liveDraft.isolatedTracks.value)
            .putString("studioRecord.micPriority", recordStudioDraft.micPriority.value)
            .putString("studioRecord.micSource", recordStudioDraft.micSource.value)
            .putFloat("studioRecord.micGain", recordStudioDraft.micGain.value)
            .putBoolean("studioRecord.micAgc", recordStudioDraft.micAgc.value)
            .putString("studioRecord.micGate", recordStudioDraft.micGate.value)
            .putFloat("studioRecord.micDenoise", recordStudioDraft.micDenoise.value)
            .putFloat("studioRecord.voiceMix", recordStudioDraft.voiceMix.value)
            .putFloat("studioRecord.callMix", recordStudioDraft.callMix.value)
            .putFloat("studioRecord.gameMix", recordStudioDraft.gameMix.value)
            .putFloat("studioRecord.masterMix", recordStudioDraft.masterMix.value)
            .putString("studioRecord.model", recordStudioDraft.model.value)
            .putString("studioRecord.controlMode", recordStudioDraft.controlMode.value)
            .putBoolean("studioRecord.shizuku", recordStudioDraft.shellRequested.value)
            .putInt("studioRecord.resolution", recordStudioDraft.resolution.intValue).putInt("studioRecord.bitrate", recordStudioDraft.bitrate.intValue)
            .putString("studioRecord.format", recordStudioDraft.format.value)
            .putString("studioRecord.captureLayout",recordStudioDraft.captureLayout.value.encode())
            .putString("studioRecord.audio",recordStudioDraft.audio.value).putInt("studioRecord.resolution",recordStudioDraft.resolution.intValue).putInt("studioRecord.bitrate",recordStudioDraft.bitrate.intValue)
            .putBoolean("studioRecord.isolatedTracks",recordStudioDraft.isolatedTracks.value).apply()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { loadSettings() }
        runCatching { ShizukuBridge.init() }
        window.statusBarColor = android.graphics.Color.BLACK
        window.navigationBarColor = android.graphics.Color.BLACK
        setContent {
            val s by MicService.state.collectAsState()
            val live by RekLiveService.state.collectAsState()
            var tab by remember { mutableIntStateOf(0) } // beta9: never restore saved tab on startup
            MaterialTheme(colorScheme = darkColorScheme(primary = Rek.Primary, onPrimary = Color.Black, secondary = Rek.Accent, background = Rek.Black,
                onBackground = Rek.Text, surface = Rek.Card, onSurface = Rek.Text, surfaceVariant = Rek.CardHigh,
                onSurfaceVariant = Rek.Sub, error = Rek.Red, outline = Rek.Line)) {
                Scaffold(containerColor = Rek.Black, contentColor = Rek.Text,
                    topBar = { Column { Header(s, live); HorizontalDividerCompat() } },
                    bottomBar = { BottomBar(tab) { tab = it } }) { pad ->
                    key(tab) {
                        val pageScroll = rememberScrollState()
                        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(pageScroll)
                            .padding(horizontal = 18.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            when (tab) {
                                0 -> {
                                    PageHeading(t("Início", "Home"), t("O que vamos criar hoje?", "What will we create today?"))
                                    if (live.busy || pendingLive != null) {
                                        ActionButton(if (live.offline || pendingLive?.offline == true) t("Abrir gravação Studio","Open Studio recording") else t("Abrir live", "Open live"), Modifier.fillMaxWidth(), primary = true) { tab = if (live.offline || pendingLive?.offline == true) 5 else 4 }
                                    } else if (s.active || s.finalizing) {
                                        Hero(s)
                                        ActionButton(t("Abrir gravação", "Open recording"), Modifier.fillMaxWidth()) { tab = 5 }
                                    } else {
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            StudioShortcut(t("Gravar tela", "Record screen"), t("Abrir gravação", "Open recording"), 5, Modifier.weight(1f)) { tab = 5 }
                                            StudioShortcut(t("Transmitir", "Broadcast"), t("Abrir Live Studio", "Open Live Studio"), 4, Modifier.weight(1f)) { tab = 4 }
                                        }
                                        Result(s)
                                    }
                                    StudioShortcut(t("Galeria", "Gallery"), t("Minhas gravações", "My recordings"), 1, Modifier.fillMaxWidth()) { tab = 1 }
                                }
                                1 -> {
                                    TextButton(onClick = { tab = 0 }) { Text(t("‹ Voltar ao início", "‹ Back to home"), color = Rek.Accent) }
                                    GalleryTab(s)
                                }
                                5 -> {
                                    PageHeading(t("Gravação", "Recording"), t("Configure e grave sua tela.", "Set up and record your screen."))
                                    val offlineActive = live.offline && live.busy || pendingLive?.offline == true
                                    if ((live.busy || pendingLive != null) && !offlineActive) {
                                        Text(t("Encerre a live antes de gravar.", "End the broadcast before recording."), color = Rek.Amber)
                                        ActionButton(t("Abrir live", "Open live"), Modifier.fillMaxWidth()) { tab = 4 }
                                    } else {
                                        if (!s.active && !s.finalizing && !offlineActive) {
                                            Segmented(listOf(false to t("Clássica","Classic"),true to "Studio"),studioRecording,true) { studioRecording = it }
                                            Text(t("Clássica: gravação direta. Studio: cenas e sobreposições. Microfone, volumes e Shizuku são os mesmos nos dois modos.","Classic: direct recording. Studio: scenes and overlays. Microphone, volume and Shizuku are shared."),color=Rek.Sub,fontSize=12.sp)
                                        }
                                        if (offlineActive || studioRecording && !s.active && !s.finalizing) {
                                            StudioTab(s,pageScroll,offline=true)
                                        } else {
                                        Hero(s)
                                        if (s.active && !s.finalizing) LiveCard(s)
                                        else if (!s.finalizing) {
                                            SourcesCard()
                                            Result(s)
                                        }
                                        if (!s.finalizing) {
                                            SectionTitle(t("Áudio compartilhado", "Shared audio"))
                                            Text(t("Ajuste sua voz, o volume do jogo e das calls uma vez para os dois modos de gravação.","Set voice, game and call volume once for both recording modes."),color=Rek.Sub,fontSize=12.sp)
                                            VoiceDrawer(s)
                                            MixDrawer(s)
                                            CallDrawer(s)
                                            SectionTitle(t("Vídeo e armazenamento","Video and storage"))
                                            VideoDrawer(s)
                                            SaveDrawer(s)
                                        }
                                        }
                                    }
                                }
                                4 -> {
                                    if (live.busy && live.offline || pendingLive?.offline == true) {
                                        Text(t("A Gravação Studio está ativa.","Studio recording is active."),color=Rek.Sub)
                                        ActionButton(t("Abrir gravação","Open recording"),Modifier.fillMaxWidth()) { tab=5 }
                                    } else StudioTab(s, pageScroll)
                                }
                                2 -> {
                                    PageHeading(t("Opções", "Options"), t("Seu REK, do seu jeito.", "Make REK yours."))
                                    RekUpdatePanel(updater, s.active || s.finalizing || live.busy || pendingLive != null, ::t)
                                    StudioShortcut(t("Diagnóstico", "Diagnostics"), t("Permissões, rotas e relatório", "Permissions, routing and report"), 3, Modifier.fillMaxWidth()) { tab = 3 }
                                    Text("REK " + versionName(), color = Rek.Sub, fontSize = 12.sp, modifier = Modifier.padding(4.dp))
                                }
                                else -> {
                                    TextButton(onClick = { tab = 2 }) { Text(t("‹ Voltar às opções", "‹ Back to options"), color = Rek.Accent) }
                                    PageHeading(t("Diagnóstico", "Diagnostics"), t("Informações técnicas da sessão.", "Technical session information."))
                                    DiagnosticTab(s)
                                }
                            }
                        }
                    }
                    if (accessibilityConsent) ConsentDialog()
                    else RekUpdateDialog(updater, s.active || s.finalizing || live.busy || pendingLive != null, ::t)
                }
            }
        }
    }

    @Composable private fun BottomBar(tab: Int, onTab: (Int) -> Unit) {
        Column(Modifier.fillMaxWidth().background(Rek.Black).navigationBarsPadding()) {
            HorizontalDividerCompat()
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to t("Início", "Home"), 5 to t("Gravação", "Recording"), 4 to "Live", 2 to t("Opções", "Options")).forEach { (i, label) ->
                    val selected = tab == i || tab == 3 && i == 2 || tab == 1 && i == 0
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                        .background(if (selected) Rek.Primary.copy(alpha = .13f) else Color.Transparent)
                        .selectable(selected, role = Role.Tab) { onTab(i) }
                        .padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        WorkspaceIcon(i, if (selected) Rek.Primary else Rek.Sub)
                        Text(label, color = if (selected) Rek.Accent else Rek.Sub, fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
                    }
                }
            }
        }
    }

    @Composable private fun Header(s: ProbeState, live: LiveStatus) {
        Row(Modifier.fillMaxWidth().background(Rek.Black).statusBarsPadding().padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Image(painterResource(R.drawable.rek_icon), contentDescription = "REK", modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)))
            Column(Modifier.weight(1f)) {
                Text("REK", fontFamily = Rek.Display, fontWeight = FontWeight.Bold, fontSize = 29.sp, lineHeight = 29.sp)
                Text("Record. Relive. Repeat.", color = Rek.Sub, fontSize = 11.sp)
            }
            val (label, color) = when {
                live.phase == "live" -> (if (live.offline) "REC" else "LIVE") to Rek.Red
                live.busy -> (if (live.offline) t("Gravação…","Recording…") else t("Live…", "Live…")) to Rek.Accent
                s.finalizing -> t("Salvando", "Saving") to Rek.Accent
                s.active && s.paused -> t("Pausado", "Paused") to Rek.Amber
                s.active -> "REC" to Rek.Red
                else -> t("Pronto", "Ready") to Rek.Green
            }
            StatusPill(label, color)
        }
    }

    @Composable private fun StudioTab(s: ProbeState, scroll: androidx.compose.foundation.ScrollState, offline: Boolean = false) {
        val draft = if (offline) recordStudioDraft else liveDraft
        val live by RekLiveService.state.collectAsState()
        var page by rememberSaveable { mutableStateOf("overview") }
        LaunchedEffect(page) { scroll.scrollTo(0) }
        androidx.activity.compose.BackHandler(page != "overview" && !draft.avatarImporting.value) { page = "overview" }
        val remoteHost = companionWorkspace.host
        val remotePeers = if (remoteHost != null) {
            val companionState by remoteHost.state.collectAsState()
            companionState.peers.filter { it.status == "connected" }
        } else emptyList()
        LiveStudioPanel(s.active || s.finalizing, pendingLive != null, draft.model.value, ::t, ::beginLive, if (offline) emptyList() else remotePeers, draft = draft, offline = offline,
            page = page, onPage = { page = it }, companionContent = { visible ->
                CompanionPanel(companionWorkspace, !s.active && !s.finalizing && !live.busy && pendingLive == null, ::t, visible)
            }) {
            startService(Intent(this@RekActivity, RekLiveService::class.java).setAction(RekLiveService.STOP))
        }
    }


    @Composable private fun HorizontalDividerCompat() {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Rek.Line))
    }

    @Composable private fun PageHeading(title: String, subtitle: String) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = Rek.Text, fontSize = 27.sp, lineHeight = 31.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = Rek.Sub, fontSize = 13.sp)
        }
    }

    @Composable private fun WorkspaceIcon(kind: Int, tint: Color) {
        Canvas(Modifier.size(24.dp)) {
            val d = size.width
            val sw = d * .08f
            when (kind) {
                0 -> {
                    val house = androidx.compose.ui.graphics.Path().apply {
                        moveTo(d*.08f,d*.44f); lineTo(d*.5f,d*.08f); lineTo(d*.92f,d*.44f)
                        lineTo(d*.79f,d*.44f); lineTo(d*.79f,d*.9f); lineTo(d*.21f,d*.9f)
                        lineTo(d*.21f,d*.44f); close()
                    }
                    drawPath(house,tint,style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
                }
                5 -> {
                    drawCircle(tint, d * .42f, style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
                    drawCircle(tint, d * .23f)
                }
                4 -> {
                    listOf(.36f, .82f, .55f).forEachIndexed { i, length ->
                        val x = d * (.22f + i * .28f)
                        drawLine(tint, Offset(x, d * (1f - length) / 2f), Offset(x, d * (1f + length) / 2f),
                            strokeWidth = sw * 1.4f, cap = StrokeCap.Round)
                    }
                }
                1 -> {
                    drawRoundRect(tint, Offset(d * .08f, d * .17f), androidx.compose.ui.geometry.Size(d * .84f, d * .66f),
                        androidx.compose.ui.geometry.CornerRadius(d * .1f), style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
                    val triangle = androidx.compose.ui.graphics.Path().apply {
                        moveTo(d * .42f, d * .34f); lineTo(d * .68f, d * .5f); lineTo(d * .42f, d * .66f); close()
                    }
                    drawPath(triangle, tint)
                }
                3 -> {
                    drawCircle(tint, d * .4f, style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
                    drawCircle(tint, d * .045f, Offset(d * .5f, d * .31f))
                    drawLine(tint, Offset(d * .5f, d * .47f), Offset(d * .5f, d * .71f), sw, StrokeCap.Round)
                }
                else -> {
                    repeat(3) { i ->
                        val y = d * (.24f + i * .26f)
                        drawLine(tint, Offset(d * .13f, y), Offset(d * .87f, y), sw, StrokeCap.Round)
                        drawCircle(Rek.Black, d * .11f, Offset(d * (if (i == 1) .65f else .35f), y))
                        drawCircle(tint, d * .1f, Offset(d * (if (i == 1) .65f else .35f), y))
                    }
                }
            }
        }
    }

    @Composable private fun StudioShortcut(title: String, subtitle: String, kind: Int, modifier: Modifier, onClick: () -> Unit) {
        Column(modifier.clip(RoundedCornerShape(18.dp)).background(Rek.Card)
            .border(1.dp, Rek.Line, RoundedCornerShape(18.dp)).clickable(role = Role.Button, onClick = onClick).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Box(Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(Rek.Primary.copy(alpha = .12f)), contentAlignment = Alignment.Center) {
                    WorkspaceIcon(kind, Rek.Accent)
                }
                Text("›", color = Rek.Sub, fontSize = 22.sp)
            }
            Text(title, color = Rek.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = Rek.Sub, fontSize = 12.sp)
        }
    }

    @Composable private fun StatCard(label: String, value: String, modifier: Modifier) {
        Column(modifier.clip(RoundedCornerShape(18.dp)).background(Rek.Card).border(1.dp, Rek.Line, RoundedCornerShape(18.dp)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(label, color = Rek.Sub, fontSize = 12.sp)
            Text(value, color = Rek.Text, fontSize = 25.sp, fontFamily = Rek.Display, fontWeight = FontWeight.Bold)
        }
    }

    @Composable private fun Hero(s: ProbeState) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp))
            .background(Brush.verticalGradient(listOf(Color(0xFF191012), Rek.Card, Rek.Card)))
            .border(1.dp, if (s.active && !s.paused) Rek.Primary.copy(alpha = .65f) else Rek.Line, RoundedCornerShape(26.dp))
            .padding(vertical = 20.dp, horizontal = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(t("CAPTURA", "CAPTURE"), color = Rek.Sub, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.8.sp)
                Badge(codec + " · " + fps + " FPS", Rek.Accent)
            }
            val seconds = s.seconds.takeIf { s.active || s.finalizing } ?: 0
            Text(String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60),
                fontFamily = Rek.Display, fontWeight = FontWeight.Bold, fontSize = 48.sp,
                color = if (s.paused) Rek.Sub else Rek.Text, lineHeight = 48.sp, letterSpacing = 1.5.sp)
            RecordButton(s.active, s.finalizing, s.paused) {
                if (s.active) startService(Intent(this@RekActivity, MicService::class.java).setAction(MicService.STOP)) else requestPermissionsForTest()
            }
            if (s.active && !s.finalizing) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (s.screenReady) ActionButton(if (s.paused) t("Continuar", "Resume") else t("Pausar", "Pause"), Modifier.weight(1f)) {
                        startService(Intent(this@RekActivity, MicService::class.java).setAction(MicService.PAUSE)) }
                    if (s.hasMic) ActionButton(if (s.micMuted) t("Ativar voz", "Unmute") else t("Mutar voz", "Mute voice"), Modifier.weight(1f)) {
                        startService(Intent(this@RekActivity, MicService::class.java).setAction(MicService.MUTE)) }
                }
            } else {
                Text(if (s.finalizing) t("Salvando vídeo…", "Saving video…") + (s.saveProgress?.let { " ${(it * 100).toInt()}%" } ?: "") else t("Iniciar gravação", "Start recording"),
                    color = Rek.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                s.saveProgress?.takeIf { s.finalizing }?.let { p ->
                    Box(Modifier.fillMaxWidth(0.7f).height(6.dp).clip(RoundedCornerShape(50)).background(Rek.Line)) {
                        Box(Modifier.fillMaxWidth(p.coerceIn(0f, 1f)).fillMaxHeight().clip(RoundedCornerShape(50)).background(Rek.Brand))
                    }
                }
                if (!s.finalizing) Text(listOfNotNull("${resolution}p", "$fps FPS", if (useShizuku) "Shizuku" else null, if (autoGallery) t("Galeria", "Gallery") else null).joinToString("  ·  "),
                    color = Rek.Sub, fontSize = 12.sp)
            }
            if (permissionError.isNotEmpty()) Text(permissionError, color = Rek.Red, fontSize = 13.sp, textAlign = TextAlign.Center)
        }
    }

    /** What gets recorded, as a 2x2 grid of toggle tiles. */
    @Composable private fun SourcesCard() {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionTitle(t("O que gravar", "What to record"), Modifier.padding(start = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Tile(t("Tela", "Screen"), t("Vídeo", "Video"), screen, true, Modifier.weight(1f)) { screen = !screen; if (!screen) micEnabled = true }
                Tile(t("Microfone", "Microphone"), t("Sua voz", "Your voice"), micEnabled, screen, Modifier.weight(1f)) { micEnabled = !micEnabled }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Tile(t("Jogo e call", "Game & call"), t("Áudio interno", "Internal audio"), playbackEnabled && screen, screen, Modifier.weight(1f)) { playbackEnabled = !playbackEnabled }
                Tile(t("Painel", "Panel"), t("Controles no jogo", "In-game controls"), floating, true, Modifier.weight(1f)) { toggleFloating(!floating) }
            }
        }
    }

    /** One short card with what is missing for recording calls; details live in Settings › Call. */
    @Composable private fun CallReadyCard(openSettings: () -> Unit) {
        val st by ShizukuBridge.status.collectAsState()
        val ready = useShizuku && st == ShizukuBridge.Status.READY
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Rek.Card)
            .border(1.dp, if (ready) Rek.Green.copy(alpha = 0.35f) else Rek.Line, RoundedCornerShape(20.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t("Gravar calls", "Record calls"), fontFamily = Rek.Display, fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.weight(1f))
                StatusPill(if (ready) t("Pronto", "Ready") else t("Falta ajustar", "Needs setup"), if (ready) Rek.Green else Rek.Amber)
            }
            Text(when {
                ready -> t("Sua voz e a voz da call entram na gravação.", "Your voice and the call audio are recorded.")
                !useShizuku && st == ShizukuBridge.Status.READY -> t("O Shizuku está pronto. Ligue o uso dele para gravar a call.", "Shizuku is ready. Turn it on to record calls.")
                st == ShizukuBridge.Status.NEEDS_PERMISSION || st == ShizukuBridge.Status.DENIED -> t("Falta permitir o REK no Shizuku.", "REK still needs Shizuku permission.")
                else -> t("Abra o Shizuku e toque em Iniciar (precisa repetir depois de reiniciar o celular).", "Open Shizuku and tap Start (needed again after every reboot).")
            }, color = Rek.Sub, fontSize = 14.sp)
            if (!ready) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    st == ShizukuBridge.Status.READY -> ActionButton(t("Usar Shizuku", "Use Shizuku"), Modifier.weight(1f), primary = true) { useShizuku = true }
                    st == ShizukuBridge.Status.NEEDS_PERMISSION -> ActionButton(t("Permitir", "Allow"), Modifier.weight(1f), primary = true) { ShizukuBridge.requestPermission() }
                    else -> ActionButton(t("Abrir Shizuku", "Open Shizuku"), Modifier.weight(1f), primary = true) { openShizuku() }
                }
                ActionButton(t("Detalhes", "Details"), Modifier.weight(1f)) { openSettings() }
            }
        }
    }

    /**
     * OBS-style mixer channel (Beta 22, fluid bars since the split-channel update): live VU bar (green/yellow/red),
     * held peak marker, clip lamp + ESTOUROU badge, volume slider and mute. Levels are
     * post-fader. When the backend really captures the call on its own track
     * (ProbeState.splitInternal) the mixer shows three honest channels — voice, call, game;
     * otherwise game + call arrive already mixed, so it shows two and never fakes a third.
     * [peakOf] picks this channel's peak out of each MicService.mixerLevels sample
     * (~50 ms / 20 Hz); [fallbackPeakDb] is the same peak from the slower ProbeState tick,
     * used only while a sample carries no value for this channel.
     */
    @Composable private fun MixerChannel(key: String, title: String, level: Float, muted: Boolean,
                                         note: String?, peakOf: (MixerLevels) -> Float?, fallbackPeakDb: Float?,
                                         onLevel: (Float) -> Unit, onMute: () -> Unit,
                                         meterLevel: Float = level) {
        var clipping by remember(key) { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Rek.CardHigh)
            .border(1.dp, if (muted) Rek.Primary.copy(alpha = .4f) else Rek.Line, RoundedCornerShape(16.dp)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, color = Rek.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (clipping) Badge(t("ESTOUROU", "CLIP"), Rek.Red)
                Text(note ?: if (muted) t("mutado", "muted") else "${(level * 100).toInt()}%",
                    color = if (muted) Rek.Red else Rek.Cyan, fontSize = 14.sp, fontFamily = Rek.Display, fontWeight = FontWeight.Bold)
            }
            LiveVu(key, meterLevel, muted, peakOf, fallbackPeakDb) { clipping = it }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Slider(level, onLevel, valueRange = 0f..1.5f, modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Rek.Sky,
                        inactiveTrackColor = Rek.Line))
                ActionButton(if (muted) t("Ativar", "Unmute") else t("Mutar", "Mute"), primary = muted) { onMute() }
            }
        }
    }

    /**
     * The bar itself, animated once per display frame (~60 fps) from the backend's 20 Hz
     * peak samples: MeterSmoother attacks instantly on a louder sample and decays at
     * 30 dB/s between samples, so it no longer steps at the old 250 ms state tick.
     * PeakHold is fed once per new sample (not per frame, or the held peak and the clip
     * latch would keep re-arming on the same sample); between samples only its decay is
     * re-read. If samples stop arriving (paused/finalizing), the bar decays to silence
     * instead of freezing lit. Only this composable recomposes per frame.
     */
    @Composable private fun LiveVu(key: String, level: Float, muted: Boolean,
                                   peakOf: (MixerLevels) -> Float?, fallbackPeakDb: Float?,
                                   onClipping: (Boolean) -> Unit) {
        val smoother = remember(key) { MeterSmoother() }
        val hold = remember(key) { PeakHold() }
        var shownDb by remember(key) { mutableStateOf<Float?>(null) }
        var heldPeak by remember(key) { mutableStateOf<Float?>(null) }
        var clipping by remember(key) { mutableStateOf(false) }
        val levelNow by rememberUpdatedState(level)
        val mutedNow by rememberUpdatedState(muted)
        val peakOfNow by rememberUpdatedState(peakOf)
        val fallbackNow by rememberUpdatedState(fallbackPeakDb)
        val onClippingNow by rememberUpdatedState(onClipping)
        LaunchedEffect(key) {
            var lastSample: Pair<Long, Float?>? = null
            var lastSampleFrameMs = 0L
            var lastAtMs: Long? = null
            var lastAtMsFrameMs = 0L
            var rawPeak: Float? = null
            while (true) withFrameMillis { frameMs ->
                val levels = MicService.mixerLevels.value
                if (levels.atMs != lastAtMs) { lastAtMs = levels.atMs; lastAtMsFrameMs = frameMs }
                val sample = levels.atMs to fallbackNow
                if (sample != lastSample) {
                    lastSample = sample; lastSampleFrameMs = frameMs
                    // If the 20 Hz samples ever stall, fall back to the ProbeState peak
                    // instead of freezing on the last mixerLevels value.
                    rawPeak = if (frameMs - lastAtMsFrameMs <= 500L) peakOfNow(levels) ?: fallbackNow else fallbackNow
                    hold.update(MixerMath.postFader(rawPeak, levelNow, mutedNow), frameMs)
                }
                val fresh = frameMs - lastSampleFrameMs <= 500L
                shownDb = smoother.update(
                    if (fresh) MixerMath.postFader(rawPeak, levelNow, mutedNow) else null, frameMs)
                heldPeak = hold.update(null, frameMs)
                clipping = hold.clipping(frameMs)
                onClippingNow(clipping)
            }
        }
        VuMeter(shownDb, heldPeak, clipping, muted)
    }

    @Composable private fun LiveCard(s: ProbeState) {
        // Keep the sliders in sync when the floating panel changes levels during the recording.
        LaunchedEffect(s.seconds, s.active) {
            if (s.active) { voiceMix = MicService.voiceLevel; callMix = MicService.callLevel; gameMix = MicService.gameLevel; autoBalance = MicService.autoBalance }
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Rek.Card).border(1.dp, Rek.Line, RoundedCornerShape(20.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SectionTitle(if (s.controlMode == "BASIC") t("Controle pelo celular", "Phone volume control") else t("Mixer ao vivo", "Live mixer"))
            if (s.controlMode == "BASIC") Text(t("Modo Básico: use os botões de volume do celular — mídia controla o jogo, volume da chamada controla os amigos (call separada). Mixer desativado neste modo. Jogo agora: ${"%.0f".format(s.mediaGain * 100)}% · Call agora: ${"%.0f".format(s.callGain * 100)}%.",
                "Basic mode: use the phone volume buttons — media controls the game, call volume controls friends (split call). Mixer disabled in this mode."), color = Rek.Sub, fontSize = 13.sp)
            if (s.controlMode != "BASIC") {
            if (s.hasMic) MixerChannel("voice", t("Minha voz", "My voice"), voiceMix, s.micMuted,
                when { s.callBlocked -> t("pausada p/ proteger a call", "paused to protect call")
                       s.silenced == true -> t("silenciada pelo Android", "silenced by Android"); else -> null },
                peakOf = { it.voicePeakDb }, fallbackPeakDb = s.voicePeakDb,
                onLevel = { voiceMix = it; MicService.voiceLevel = it
                    // Manual voice adjustment wins over automatic balance for this recording.
                    if (autoBalance) { autoBalance = false; MicService.autoBalance = false } },
                onMute = { startService(Intent(this@RekActivity, MicService::class.java).setAction(MicService.MUTE)) })
            if (s.hasPlayback && s.splitInternal) {
                MixerChannel("call", t("Call (amigos)", "Call (friends)"), callMix, s.callMuted,
                    if (s.controlMode != "MIX") "${(callMix * 100).toInt()}% × chamada ${(s.callGain * 100).toInt()}%" else null,
                    peakOf = { it.callPeakDb }, fallbackPeakDb = s.callPeakDb,
                    onLevel = { callMix = it; MicService.callLevel = it },
                    onMute = { MicService.toggleCallMute() },
                    meterLevel = callMix * s.callGain)
                MixerChannel("game", t("Jogo", "Game"), gameMix, s.internalMuted,
                    if (s.followMediaVolume) "${(gameMix * 100).toInt()}% × mídia ${(s.mediaGain * 100).toInt()}%" else null,
                    peakOf = { it.gamePeakDb }, fallbackPeakDb = s.gamePeakDb ?: s.playbackPeakDb,
                    onLevel = { gameMix = it; MicService.gameLevel = it },
                    onMute = { MicService.toggleInternalMute() },
                    meterLevel = gameMix * s.mediaGain)
            } else if (s.hasPlayback) MixerChannel("game",
                if (s.shizuku?.contains("call") == true) t("Jogo + call (amigos)", "Game + call (friends)")
                else t("Áudio interno (jogo)", "Internal audio (game)"),
                gameMix, s.internalMuted,
                if (s.followMediaVolume) "${(gameMix * 100).toInt()}% × mídia ${(s.mediaGain * 100).toInt()}%" else null,
                peakOf = { it.gamePeakDb }, fallbackPeakDb = s.playbackPeakDb,
                onLevel = { gameMix = it; MicService.gameLevel = it },
                onMute = { MicService.toggleInternalMute() },
                meterLevel = gameMix * s.mediaGain)
            }
            if (s.controlMode != "BASIC") Text(t("Barrinha verde = bom, amarela = alto, vermelha = estourando. O risquinho branco é o pico. Mutar silencia o canal só na gravação, no trecho em que ficar mutado; você continua ouvindo o jogo e a call, e os amigos continuam te ouvindo. Mexer no volume da voz desliga o equilíbrio automático nesta gravação.",
                "Green = good, yellow = loud, red = clipping. The white tick is the held peak. Muting silences the channel only in the recording, for exactly the stretch it stays muted; you keep hearing the game and the call, and friends keep hearing you. Moving the voice slider turns automatic balance off for this recording."),
                color = Rek.Sub, fontSize = 12.sp)
            val shz = s.shizuku
            when {
                shz != null && (shz.startsWith("failed") || shz == "unavailable") -> Text("Shizuku: $shz", color = Rek.Amber, fontSize = 12.sp)
                shz != null -> Badge("Shizuku · $shz", Rek.Green)
                s.inCall && !s.accessibility -> Text(t("Call detectada sem Shizuku: sua voz pode não entrar.", "Call detected without Shizuku: your voice may be missing."), color = Rek.Amber, fontSize = 12.sp)
            }
            Level(t("Sensibilidade do mic", "Mic sensitivity"), "+${gain.toInt()} dB", gain, 0f..30f) { gain = it; MicService.liveGain = it }
        }
    }

    /** In-app gallery (Beta 20): REK recordings from Movies/REK and videos kept only in the app. */
    @Composable private fun GalleryTab(s: ProbeState) {
        var items by remember { mutableStateOf<List<RekVideo>?>(null) }
        var playing by remember { mutableStateOf<RekVideo?>(null) }
        var confirmDelete by remember { mutableStateOf<RekVideo?>(null) }
        var cleaning by remember { mutableStateOf<RekVideo?>(null) }
        var filter by rememberSaveable { mutableIntStateOf(0) }
        LaunchedEffect(galleryVersion, s.galleryUri, s.video, s.active) {
            items = withContext(Dispatchers.IO) { GalleryRepo.list(this@RekActivity) }
        }
        PageHeading(t("Galeria", "Gallery"), t("Reviva seus melhores momentos.", "Relive your best moments."))
        items?.let { all ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatCard(t("Vídeos", "Videos"), all.size.toString(), Modifier.weight(1f))
                StatCard(t("Armazenamento", "Storage"), GalleryRepo.sizeLabel(all.sumOf { it.bytes.coerceAtLeast(0L) }), Modifier.weight(1f))
            }
        }
        Segmented(listOf(0 to t("Todos", "All"), 1 to t("No celular", "Device"), 2 to t("No app", "In app")), filter, true) { filter = it }
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED) {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Rek.Card).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(t("Vídeos de antes de reinstalar o app não aparecem sem permissão.", "Videos from before a reinstall need permission."), color = Rek.Sub, fontSize = 12.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { videoPermission.launch(Manifest.permission.READ_MEDIA_VIDEO) }) { Text(t("Permitir", "Allow"), color = Rek.Cyan) }
            }
        }
        val list = items?.filter { filter == 0 || filter == 1 && it.file == null || filter == 2 && it.file != null }
        when {
            list == null -> Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Rek.Cyan) }
            list.isEmpty() -> Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Rek.Card).padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (filter == 0) t("Nenhuma gravação ainda", "No recordings yet") else t("Nenhum vídeo neste filtro", "No videos in this filter"), fontFamily = Rek.Display, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                Text(if (filter == 0) t("Seus vídeos aparecem aqui depois de gravar.", "Your videos show up here after recording.") else t("Selecione Todos para ver a galeria completa.", "Select All to see the entire gallery."), color = Rek.Sub, fontSize = 14.sp, textAlign = TextAlign.Center)
            }
            else -> list.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { v -> VideoCard(v, Modifier.weight(1f)) { playing = v } }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
        playing?.let { v -> PlayerDialog(v, onClose = { playing = null }, onDelete = { confirmDelete = v },
            onClean = { cleaning = v }) }
        cleaning?.let { v -> MossCleanDialog(v, pt, onClose = { cleaning = null },
            onDone = { cleaning = null; playing = null; galleryVersion++ }) }
        confirmDelete?.let { v ->
            AlertDialog(onDismissRequest = { confirmDelete = null }, containerColor = Rek.Card, titleContentColor = Rek.Text, textContentColor = Rek.Text,
                title = { Text(t("Apagar vídeo?", "Delete video?"), fontFamily = Rek.Display, fontWeight = FontWeight.Bold) },
                text = { Text(t("O vídeo será removido do celular.", "The video will be removed from the phone.")) },
                confirmButton = { TextButton(onClick = { confirmDelete = null; playing = null; deleteVideo(v) }) { Text(t("Apagar", "Delete"), color = Rek.Red) } },
                dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(t("Cancelar", "Cancel"), color = Rek.Sub) } })
        }
    }

    @Composable private fun VideoCard(v: RekVideo, modifier: Modifier, onOpen: () -> Unit) {
        val thumb by produceState<android.graphics.Bitmap?>(null, v.uri) { value = withContext(Dispatchers.IO) { GalleryRepo.thumbnail(this@RekActivity, v) } }
        Column(modifier.clip(RoundedCornerShape(18.dp)).background(Rek.Card).border(1.dp, Rek.Line, RoundedCornerShape(18.dp))
            .clickable(onClickLabel = t("Assistir", "Play")) { onOpen() }) {
            Box(Modifier.fillMaxWidth().aspectRatio(1.12f).background(Rek.CardHigh), contentAlignment = Alignment.Center) {
                thumb?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
                    ?: Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Rek.Sub)
                Text(clock(v.durationMs / 1000), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xB3000000)).padding(horizontal = 6.dp, vertical = 2.dp))
                if (v.file != null) Text(t("só no app", "app only"), color = Rek.Amber, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xB3000000)).padding(horizontal = 6.dp, vertical = 2.dp))
            }
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Text(SimpleDateFormat(if (pt) "dd/MM · HH:mm" else "MMM d · HH:mm", Locale.getDefault()).format(Date(v.dateMs)), color = Rek.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(GalleryRepo.sizeLabel(v.bytes), color = Rek.Sub, fontSize = 12.sp)
            }
        }
    }

    @Composable private fun PlayerDialog(v: RekVideo, onClose: () -> Unit, onDelete: () -> Unit, onClean: () -> Unit) {
        Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            var view by remember { mutableStateOf<VideoView?>(null) }
            DisposableEffect(v.uri) { onDispose { runCatching { view?.stopPlayback() } } }
            Column(Modifier.fillMaxSize().background(Rek.Black)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onClose) { Text("✕", color = Rek.Text, fontSize = 20.sp) }
                    Text(SimpleDateFormat("dd/MM/yyyy · HH:mm", Locale.getDefault()).format(Date(v.dateMs)), color = Rek.Text, fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text(clock(v.durationMs / 1000), color = Rek.Sub, fontSize = 13.sp, modifier = Modifier.padding(end = 12.dp))
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    AndroidView(factory = { ctx ->
                        VideoView(ctx).apply {
                            val controller = MediaController(ctx); controller.setAnchorView(this); setMediaController(controller)
                            setVideoURI(v.uri); setOnPreparedListener { start() }
                            view = this
                        }
                    }, modifier = Modifier.fillMaxSize())
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ActionButton(t("Limpar ruído (IA)", "Clean noise (AI)"), Modifier.weight(1f), primary = true) { onClean() }
                }
                Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ActionButton(t("Compartilhar", "Share"), Modifier.weight(1f)) { if (v.file != null) share(v.file) else shareUri(v.uri) }
                    ActionButton(t("Abrir em…", "Open in…"), Modifier.weight(1f)) {
                        val u = if (v.file != null) FileProvider.getUriForFile(this@RekActivity, "${packageName}.files", v.file) else v.uri
                        open(u)
                    }
                    ActionButton(t("Apagar", "Delete"), Modifier.weight(0.8f)) { onDelete() }
                }
            }
        }
    }

    private fun deleteVideo(v: RekVideo) {
        if (v.file != null) { v.file.delete(); galleryVersion++; return }
        try { contentResolver.delete(v.uri, null, null); galleryVersion++ }
        catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= 30) runCatching {
                val pi = MediaStore.createDeleteRequest(contentResolver, listOf(v.uri))
                deleteRequest.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            }
        }
    }

    @Composable private fun DiagnosticTab(s: ProbeState) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Rek.Card).border(1.dp, Rek.Line, RoundedCornerShape(20.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionTitle(t("Estado do áudio", "Audio state"))
            listOf(t("Microfone", "Microphone") to s.micStatus, t("Fonte ativa", "Active source") to s.micSource,
                "Shizuku" to (s.shizuku ?: when (ShizukuBridge.status.collectAsState().value) {
                    ShizukuBridge.Status.READY -> if (useShizuku) t("ligado", "on") else t("pronto, não usado", "ready, not used")
                    ShizukuBridge.Status.NEEDS_PERMISSION -> t("falta permissão", "needs permission")
                    ShizukuBridge.Status.DENIED -> t("negado", "denied")
                    ShizukuBridge.Status.UNSUPPORTED -> t("atualizar", "update")
                    ShizukuBridge.Status.NOT_RUNNING -> t("desligado", "off")
                }),
                t("Rota", "Route") to s.route, t("Modo de áudio", "Audio mode") to s.audioMode,
                t("Silenciado pelo Android", "Silenced by Android") to when (s.silenced) { true -> t("sim", "yes"); false -> t("não", "no"); null -> "—" },
                t("Áudio interno", "Internal audio") to s.playbackStatus,
                t("Reinícios / proteções", "Restarts / guards") to "${s.micRestarts} / ${s.guardYields}",
                t("Lacunas preenchidas", "Gaps filled") to "${s.micPaddedMs} ms").forEach { (k, v) ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                    Text(k, color = Rek.Sub, fontSize = 13.sp, lineHeight = 17.sp, modifier = Modifier.weight(1f))
                    Text(v, color = Rek.Text, fontSize = 13.sp, lineHeight = 17.sp, textAlign = TextAlign.End, modifier = Modifier.weight(1.3f))
                }
            }
            s.report?.let { report -> ActionButton(t("Enviar relatório da call", "Share call report"), Modifier.fillMaxWidth(), primary = true) {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report), "REK")) } }
                ?: Text(t("O relatório aparece aqui depois de uma gravação.", "The report appears here after a recording."), color = Rek.Sub, fontSize = 13.sp)
        }
        Text("REK ${versionName()} · " + t("Avise os participantes antes de gravar uma call.", "Tell participants before recording a call."),
            color = Rek.Sub, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
    }

    private fun versionName() = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"

    @Composable private fun Result(s: ProbeState) {
        if (s.active || (s.video == null && s.galleryUri == null && s.raw == null && s.internal == null)) return
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Rek.Card).border(1.dp, Rek.Blue.copy(alpha = 0.55f), RoundedCornerShape(20.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionTitle(t("Última gravação", "Last recording"))
            Text("${clock(s.seconds)} · " + friendlyMessage(s.message), color = Rek.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            if (s.video != null || s.galleryUri != null) {
                val video = s.video
                when {
                    s.galleryUri != null -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Badge(t("Salvo na galeria ✓", "Saved to gallery ✓"), Rek.Green)
                        Text(t("Filmes › REK", "Movies › REK"), color = Rek.Sub, fontSize = 12.sp)
                    }
                    s.galleryStatus?.startsWith("failed") == true -> Text(t("Falha ao salvar na galeria: ", "Gallery save failed: ") + s.galleryStatus, color = Rek.Red, fontSize = 12.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (s.galleryUri == null && video != null) ActionButton(if (gallerySaving) t("Salvando…", "Saving…") else t("Salvar na galeria", "Save to gallery"), Modifier.weight(1f), primary = true, enabled = !gallerySaving) { saveToGallery(video) }
                    else if (s.galleryUri != null) ActionButton(t("Abrir vídeo", "Open video"), Modifier.weight(1f), primary = true) { open(Uri.parse(s.galleryUri)) }
                    ActionButton(t("Compartilhar", "Share"), Modifier.weight(1f)) { s.galleryUri?.let { shareUri(Uri.parse(it)) } ?: video?.let { share(it) } }
                }
            }
            Drawer("files", t("Faixas separadas", "Separate tracks"), t("Voz original, voz tratada e áudio interno (WAV)", "Original voice, processed voice and internal audio (WAV)")) {
                s.treated?.let { ActionButton(t("Voz tratada", "Processed voice"), Modifier.fillMaxWidth()) { share(it) } }
                s.raw?.let { ActionButton(t("Voz original", "Original voice"), Modifier.fillMaxWidth()) { share(it) } }
                s.internal?.let { ActionButton(t("Áudio interno", "Internal audio"), Modifier.fillMaxWidth()) { share(it) } }
            }
            TextButton(onClick = { s.raw?.delete(); s.treated?.delete(); s.video?.delete(); s.internal?.delete(); MicService.state.value = ProbeState() }) {
                Text(t("Apagar arquivos do app (a cópia da galeria fica)", "Delete app files (gallery copy stays)"), color = Rek.Sub, fontSize = 13.sp)
            }
        }
    }

    /** Shizuku (main path) and REK Control (fallback) in one place, with short texts. */
    @Composable private fun CallDrawer(s: ProbeState) {
        val status by ShizukuBridge.status.collectAsState()
        val ready = status == ShizukuBridge.Status.READY
        val badge = when (status) {
            ShizukuBridge.Status.READY -> (if (useShizuku) t("ligado", "on") else t("pronto", "ready")) to Rek.Green
            ShizukuBridge.Status.NEEDS_PERMISSION -> t("permitir", "allow") to Rek.Amber
            ShizukuBridge.Status.DENIED -> t("negado", "denied") to Rek.Red
            ShizukuBridge.Status.UNSUPPORTED -> t("atualizar", "update") to Rek.Amber
            ShizukuBridge.Status.NOT_RUNNING -> t("desligado", "off") to Rek.Sub
        }
        Drawer("call", t("Calls (Shizuku)", "Calls (Shizuku)"), t("Sua voz e a voz da call, sem root", "Your voice and call audio, no root"), badge = badge) {
            when (status) {
                ShizukuBridge.Status.READY -> Toggle(t("Usar Shizuku nas gravações", "Use Shizuku for recordings"),
                    t("Grava sua voz e a call com permissão de depuração", "Records your voice and the call with debugging permission"), useShizuku, !s.active) { useShizuku = it }
                ShizukuBridge.Status.NEEDS_PERMISSION -> ActionButton(t("Permitir o REK no Shizuku", "Allow REK in Shizuku"), Modifier.fillMaxWidth(), primary = true) { ShizukuBridge.requestPermission() }
                ShizukuBridge.Status.DENIED -> Text(t("Permissão negada. No Shizuku, abra Apps autorizados e ative o REK.", "Permission denied. In Shizuku, open Authorized apps and enable REK."), color = Rek.Red, fontSize = 13.sp)
                ShizukuBridge.Status.UNSUPPORTED -> Text(t("Atualize o Shizuku (versão 13 ou mais nova).", "Update Shizuku (version 13 or newer)."), color = Rek.Amber, fontSize = 13.sp)
                ShizukuBridge.Status.NOT_RUNNING -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionTitle(t("Como ligar", "How to start"))
                    listOf(t("Instale o Shizuku pela Play Store.", "Install Shizuku from the Play Store."),
                        t("Ative as Opções do desenvolvedor (toque 7x em Número de compilação).", "Enable Developer options (tap Build number 7 times)."),
                        t("No Shizuku, pareie pela Depuração sem fio (precisa de Wi-Fi).", "In Shizuku, pair via Wireless debugging (Wi-Fi needed)."),
                        t("Toque em Iniciar e volte ao REK.", "Tap Start and come back to REK.")).forEachIndexed { i, step ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("${i + 1}", color = Rek.Cyan, fontFamily = Rek.Display, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Text(step, color = Rek.Text, fontSize = 14.sp)
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionButton(t("Abrir Shizuku", "Open Shizuku"), Modifier.weight(1f)) { openShizuku() }
                ActionButton(t("Verificar", "Check"), Modifier.weight(1f)) { ShizukuBridge.refresh() }
            }
            if (ready) Text(t("Avise todos na call antes de gravar.", "Tell everyone on the call before recording."), color = Rek.Amber, fontSize = 12.sp)
            SectionTitle(t("Alternativa sem Shizuku", "Without Shizuku"))
            Toggle("REK Control", t("Acessibilidade: painel flutuante e, em alguns celulares, sua voz na call", "Accessibility: floating panel and, on some phones, your voice in calls"),
                accessibilityEnabled, !s.active) { if (accessibilityEnabled) startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) else accessibilityConsent = true }
            if (!accessibilityEnabled) TextButton(onClick = { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }, enabled = !s.active) {
                Text(t("Opção bloqueada? Informações do app › ⋮ › Permitir configurações restritas", "Greyed out? App info › ⋮ › Allow restricted settings"), color = Rek.Sky, fontSize = 12.sp)
            }
        }
    }

    private fun openShizuku() {
        val launch = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
        runCatching { startActivity(launch ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=moe.shizuku.privileged.api"))) }
    }

    @Composable private fun VideoDrawer(s: ProbeState) {
        Drawer("video", t("Vídeo", "Video"), "${resolution}p · $fps FPS · $codec · $bitrate Mbps") {
            SectionTitle(t("Resolução", "Resolution"))
            Segmented(listOf(480 to "480p", 720 to "720p", 1080 to "1080p", 1440 to "1440p"), resolution, !s.active) { resolution = it }
            SectionTitle(t("Quadros por segundo", "Frame rate"))
            Segmented(listOf(24 to "24", 30 to "30", 60 to "60"), fps, !s.active) { fps = it }
            SectionTitle("Codec")
            Segmented(listOf("H264" to "H.264", "H265" to "H.265"), codec, !s.active) { codec = it }
            Level(t("Qualidade (bitrate)", "Quality (bitrate)"), "$bitrate Mbps", bitrate.toFloat(), 2f..24f, !s.active, steps = 21,
                hint = t("Mais alto = vídeo mais nítido e arquivo maior.", "Higher = sharper video and bigger file.")) { bitrate = it.toInt() }
        }
    }

    @Composable private fun MixDrawer(s: ProbeState, initiallyOpen: Boolean = false) {
        fun pct(v: Float) = "${(v * 100).toInt()}%"
        Drawer("mix", t("Volumes", "Volumes"), (if (autoBalance) t("Auto · ", "Auto · ") else "") + t("Voz ", "Voice ") + pct(voiceMix) + " · Call " + pct(callMix) + t(" · Jogo ", " · Game ") + pct(gameMix) + " · " + t("Destaque ", "Priority ") + "${duck.toInt()} dB", initiallyOpen = initiallyOpen) {
            Toggle(t("Equilibrar voz e call automaticamente", "Balance voice and call automatically"),
                t("Mede os dois volumes no fim e deixa sua voz um pouco acima da call", "Measures both levels at the end and puts your voice slightly above the call"), autoBalance) { autoBalance = it; MicService.autoBalance = it }
            Text(t("Controle de volume", "Volume control"), color = Rek.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Segmented(listOf("BASIC" to t("Básico", "Basic"), "MIX" to "Mix", "ADVANCED" to t("Avançado", "Advanced")), controlMode, playbackEnabled) {
                controlMode = it; MicService.controlMode = it
                MicService.followMediaVolume = it != "MIX"; MicService.followCallVolume = it != "MIX"
            }
            Text(when (controlMode) {
                "BASIC" -> t("Controle em mídia do celular: botões de volume controlam a gravação — mídia = jogo, volume da chamada = amigos (com call separada pelo Shizuku). Mixer some/desativa. Sem separação, jogo+call seguem a mídia juntos. Volume do início é a referência; zero silencia o canal.",
                    "Phone media control: volume buttons control the recording — media = game, call volume = friends (split call). Mixer hidden/disabled.")
                "ADVANCED" -> t("Mídia + chamada + mixer juntos: botões do celular e sliders multiplicam. Sem separação, jogo+call seguem a mídia juntos.",
                    "Media + call + mixer together: phone buttons and sliders multiply.")
                else -> t("Só o mixer: sliders controlam tudo, botões do celular não afetam a gravação.",
                    "Mixer only: sliders control everything, phone buttons do not affect the recording.")
            }, color = Rek.Sub, fontSize = 12.sp)
            if (controlMode != "BASIC") {
            Level(t("Sua voz", "Your voice"), pct(voiceMix), voiceMix, 0f..1.5f, hint = if (autoBalance) t("Ajuste fino por cima do equilíbrio automático.", "Fine-tune on top of automatic balance.") else null) { voiceMix = it; MicService.voiceLevel = it }
            Level(t("Call (amigos)", "Call (friends)"), pct(callMix), callMix, 0f..1.5f, enabled = playbackEnabled,
                hint = t("Vale quando o Shizuku separa a call do jogo. Sem Shizuku, a call não é capturada separada e entra junto no volume do Jogo.",
                    "Applies when Shizuku captures the call separately from the game. Without Shizuku the call is not captured separately and follows the Game volume.")) { callMix = it; MicService.callLevel = it }
            Level(t("Jogo", "Game"), pct(gameMix), gameMix, 0f..1.5f, enabled = playbackEnabled,
                hint = t("Sem Shizuku, este volume vale para jogo e call juntos.", "Without Shizuku, this volume covers game and call together.")) { gameMix = it; MicService.gameLevel = it }
            Level(t("Volume geral da gravação", "Recording master volume"), pct(masterMix), masterMix, 0f..1.5f) { masterMix = it; MicService.masterLevel = it }
            }
            Text(t("Exclusivo do motor clássico: equilíbrio automático, destaque da voz e monitoramento de microfone.","Classic engine only: automatic balance, voice ducking and microphone monitoring."),color=Rek.Sub,fontSize=12.sp)
            Level(t("Destaque da sua voz", "Voice priority"), if (duck < 0.5f) t("desligado", "off") else "-${duck.toInt()} dB", duck, 0f..12f, steps = 11,
                hint = t("Abaixa jogo e call enquanto você fala (só na gravação).", "Lowers game and call while you talk (recording only).")) { duck = it; MicService.duckDb = it }
            Text(t("Dá para mudar durante a gravação; vale para o vídeo final.", "Can be changed while recording; applies to the final video."), color = Rek.Sub, fontSize = 12.sp)
        }
    }

    @Composable private fun VoiceDrawer(s: ProbeState) {
        Drawer("voice", t("Microfone", "Microphone"), micPriority.lowercase().replaceFirstChar { it.uppercase() } + " · " + model + " · " + source) {
            Text(t("Escolha como captar e limpar sua voz. Os ajustes do microfone também valem no Studio.","Choose how to capture and clean your voice. Microphone settings also apply to Studio."),color=Rek.Sub,fontSize=12.sp)
            SectionTitle(t("Prioridade do microfone", "Microphone priority"))
            Segmented(listOf("SOLO" to "Solo", "CALL" to "Call"), micPriority, !s.active) { micPriority = it; MicService.micPriority = it }
            Text(t("Solo: gravar sozinho, prioridade no seu mic e nas reduções. Call: gravar em call com amigos, prioridade no mic da call.",
                "Solo: record alone, priority on your mic and reductions. Call: record in a call with friends, priority on the call mic."), color = Rek.Sub, fontSize = 12.sp)
            SectionTitle(t("Fonte do microfone", "Microphone source"))
            SelectBox(listOf(
                "MIC" to t("MIC — Microfone (recomendado)", "MIC — Microphone (recommended)"),
                "DEFAULT" to t("Padrão — Padrão do Android", "Default — Android default"),
                "VOICE_RECOGNITION" to t("VR — Reconhecimento de voz", "VR — Voice recognition"),
                "UNPROCESSED" to t("RAW — Sem processamento", "RAW — Unprocessed"),
                "CAMCORDER" to t("CAM — Câmera", "CAM — Camcorder"),
                "VOICE_COMMUNICATION" to t("CALL — Chamada", "CALL — Voice communication")), source, !s.active) { source = it }
            Level(t("Sensibilidade do mic", "Mic sensitivity"), "+${gain.toInt()} dB", gain, 0f..30f) { gain = it; MicService.liveGain = it }
            Toggle(t("Ganho automático", "Automatic gain"), t("Equilibra fala baixa e alta.", "Evens out quiet and loud speech."), agc, !s.active) { agc = it }
            SectionTitle(t("Redução de ruído (IA)", "Noise reduction (AI)"))
            Segmented(listOf("Off" to t("Desligado", "Off"), "DF3" to "DeepFilter", "GTCRN" to "GTCRN"), model, !s.active) { model = it }
            if (model != "Off") Level(t("Força da redução", "Reduction strength"), "${denoiseIntensity.toInt()}%", denoiseIntensity, 0f..100f) { denoiseIntensity = it; MicService.denoiseIntensity = it }
            SectionTitle(t("Gate de ruído", "Noise gate"))
            Segmented(listOf("OFF" to t("Desligado", "Off"), "LIGHT" to t("Leve", "Light"), "STANDARD" to t("Padrão", "Standard"), "STRONG" to t("Forte", "Strong")), gateMode, true) { gateMode = it; MicService.gateMode = it }
            Toggle(t("Ouvir minha voz", "Hear my voice"), t("Monitoramento da voz processada. Use fone.", "Processed-voice monitoring. Use headphones."),
                monitorEnabled) { monitorEnabled = it; MicService.monitorEnabled = it }
            if (monitorEnabled) Level(t("Volume do monitoramento", "Monitor volume"), "${(monitorVolume * 100).toInt()}%", monitorVolume, 0f..1f) { monitorVolume = it; MicService.monitorVolume = it }
            MossModelSection(pt)
        }
    }

    @Composable private fun SaveDrawer(s: ProbeState) {
        Drawer("save", t("Salvar e painel", "Saving & panel"), (if (autoGallery) t("Galeria automática", "Auto gallery") else t("Só no app", "App only")) + " · " + (if (floating) t("painel ligado", "panel on") else t("painel desligado", "panel off"))) {
            Toggle(t("Salvar na galeria automaticamente", "Save to gallery automatically"), t("Vídeo final com voz + jogo em Filmes › REK", "Final video with voice + game in Movies › REK"), autoGallery, !s.active) { autoGallery = it }
            Toggle(t("Painel flutuante", "Floating panel"), t("Cronômetro, pausar, mutar e parar por cima do jogo", "Timer, pause, mute and stop over your game"), floating, !s.active) { toggleFloating(it) }
            Toggle(t("Começar invisível", "Start invisible"), t("O painel fica transparente e não aparece no vídeo. Toque onde ele está para mostrar; toque de novo para abrir.",
                "The panel is transparent and not in the video. Tap where it is to show it; tap again to open."), floatingHidden, !s.active && floating) { floatingHidden = it }
        }
    }

    @Composable private fun ConsentDialog() {
        AlertDialog(onDismissRequest = { accessibilityConsent = false }, containerColor = Rek.Card, titleContentColor = Rek.Text, textContentColor = Rek.Text,
            title = { Text("REK Control", fontFamily = Rek.Display, fontWeight = FontWeight.Bold) },
            text = { Text(t("O REK Control recebe apenas o acionamento do botão de acessibilidade (pausar/continuar) e exibe os controles flutuantes do próprio REK. Não lê janelas, mensagens ou teclas, não executa gestos, não inicia gravações e não coleta nem compartilha dados pela API de acessibilidade. Com ele ativo, o Android aplica ao REK as regras de microfone de serviços de acessibilidade, o que pode permitir gravar a sua própria voz durante chamadas. Isso não libera o áudio dos outros participantes. Avise quem estiver na chamada antes de gravar. Você pode desativá-lo a qualquer momento.",
                "REK Control only receives accessibility-button presses (pause/resume) and shows REK's own floating controls. It does not read windows, messages or keys, perform gestures, start recordings, or collect/share data through the accessibility API. While enabled, Android applies accessibility-service microphone rules to REK, which may allow recording your own voice during calls. It does not unlock other participants' audio. Tell people on the call before recording. You can disable it at any time.")) },
            confirmButton = { TextButton(onClick = { accessibilityConsent = false; startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text(t("Concordo · abrir configurações", "Agree · open settings"), color = Rek.Cyan) } },
            dismissButton = { TextButton(onClick = { accessibilityConsent = false }) { Text(t("Cancelar", "Cancel"), color = Rek.Sub) } })
    }

    private fun friendlyMessage(m: String) = when {
        m.startsWith("Saved (3-hour") -> t("limite de 3 horas", "3-hour limit")
        m.startsWith("Saved (storage") -> t("parou: armazenamento quase cheio", "stopped: storage almost full")
        m == "Saved" -> t("salvo", "saved")
        m.startsWith("Audio mux failed") -> t("vídeo salvo sem áudio (falha na mixagem)", "video saved without audio (mix failed)")
        m.startsWith("Video saved without audio") -> t("vídeo salvo sem áudio", "video saved without audio")
        else -> m
    }

    private fun toggleFloating(enabled: Boolean) {
        floating = enabled
        if (enabled && !accessibilityEnabled && !Settings.canDrawOverlays(this))
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }
    private fun saveToGallery(video: File) {
        if (gallerySaving) return
        gallerySaving = true
        thread(name = "REK gallery") {
            val result = runCatching { GalleryExport.saveVideo(this, video).toString() }
            runOnUiThread {
                gallerySaving = false
                MicService.state.value = MicService.state.value.copy(galleryUri = result.getOrNull(),
                    galleryStatus = if (result.isSuccess) "saved" else "failed: " + (result.exceptionOrNull()?.javaClass?.simpleName ?: "?"))
            }
        }
    }
    private fun open(uri: Uri) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
    }
    private fun beginLive(request: LiveRequest) {
        if (MicService.state.value.active || MicService.state.value.finalizing || RekLiveService.state.value.busy || pendingLive != null) return
        if (request.shizuku && (Build.VERSION.SDK_INT < 34 || ShizukuBridge.refresh() != ShizukuBridge.Status.READY)) {
            RekLiveService.state.value = LiveStatus("error", message = "shizuku_unavailable",offline=request.offline)
            return
        }
        discardPendingCompanion()
        if (request.remotePeer != null || request.programPeer != null) {
            val lease = companionWorkspace.detachHostForLive(request.remotePeer,request.programPeer)
            if (lease == null) {
                RekLiveService.state.value = LiveStatus("error", message = "remote_unavailable",offline=request.offline)
                return
            }
            lease.remoteControls = request.remoteControls
            pendingCompanionToken = CompanionLiveHandoff.offer(lease)
        } else companionWorkspace.close()
        saveSettings()
        pendingLive = request
        val missing = buildList {
            if ((request.camera != null || request.avatar?.tracking == true || request.track3D) &&
                ContextCompat.checkSelfPermission(this@RekActivity, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
                add(Manifest.permission.CAMERA)
            if (RecordingAudioMode.needsAudioPermission(request.audio)&&ContextCompat.checkSelfPermission(this@RekActivity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this@RekActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (missing.isEmpty()) requestLiveProjection() else livePermissions.launch(missing.toTypedArray())
    }

    private fun requestLiveProjection() {
        val request=pendingLive?:return
        try {
            liveProjection.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
        } catch (_: Exception) {
            pendingLive = null
            discardPendingCompanion()
            RekLiveService.state.value = LiveStatus("error", message = "projection",offline=request.offline)
        }
    }

    private fun requestPermissionsForTest() {
        if (RekLiveService.state.value.busy || pendingLive != null) return
        permissionError = ""
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else requestMic()
    }
    private fun requestMic() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin()
        else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }
    private fun begin() {
        if (screen) projectionPermission.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
        else launchCapture(null)
    }
    private fun launchCapture(data: Intent?) {
        companionWorkspace.close()
        if (RekLiveService.state.value.busy || pendingLive != null) return
        saveSettings()
        try {
            ContextCompat.startForegroundService(this, Intent(this, MicService::class.java).setAction(MicService.START)
                .putExtra("projection", data).putExtra("gain", gain).putExtra("agc", agc).putExtra("model", model).putExtra("source", source)
                .putExtra("gateMode", gateMode).putExtra("denoiseIntensity", denoiseIntensity).putExtra("monitorEnabled", monitorEnabled).putExtra("monitorVolume", monitorVolume).putExtra("micEnabled", micEnabled).putExtra("floating", floating && (RekControlAccessibilityService.instance != null || Settings.canDrawOverlays(this)))
                .putExtra("codec", codec).putExtra("resolution", resolution).putExtra("fps", fps).putExtra("bitrate", bitrate)
                .putExtra("playbackEnabled", playbackEnabled).putExtra("voiceMix", voiceMix).putExtra("callMix", callMix).putExtra("gameMix", gameMix)
                .putExtra("masterMix", masterMix).putExtra("duck", duck).putExtra("autoBalance", autoBalance).putExtra("controlMode", controlMode).putExtra("echoReduce", echoReduce).putExtra("micNoFx", micNoFx).putExtra("micPriority", micPriority).putExtra("autoGallery", autoGallery).putExtra("floatingHidden", floatingHidden)
                .putExtra("shizuku", useShizuku && ShizukuBridge.refresh() == ShizukuBridge.Status.READY)
                .putExtra("shizukuWanted", useShizuku).putExtra("shizukuStatus", ShizukuBridge.status.value.name))
        } catch (e: Exception) { permissionError = e.javaClass.simpleName }
    }
    fun shareUri(uri: Uri) {
        runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/mp4")
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "REK")) }
    }
    private fun share(file: File) {
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(this, "${packageName}.files", file)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(if (file.extension == "mp4") "video/mp4" else "audio/wav")
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "REK"))
    }
}
