package com.poise.android.rek

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import android.view.WindowManager
import android.util.DisplayMetrics
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal class LiveRequest(val endpoint: String, val key: String, val audio: String,
    val resolution: Int, val bitrate: Int, val localCopy: Boolean, val model: String, val shizuku: Boolean,
    val browser: LiveBrowserConfig? = null, val camera: LiveCameraConfig? = null,
    val avatar: LiveAvatarConfig? = null, val remotePeer: String? = null,
    val remotePlacement: LiveLayerPlacement = LiveLayerPlacement(x = 100f,y = 100f,size = 28f),
    val programPeer: String? = null, val chat: LiveChatConfig? = null, val remoteControls: Boolean = false, val isolatedTracks: Boolean = false, val format: String = "AUTO", val offline: Boolean = false, val track3D: Boolean = false, val captureLayout:StudioCaptureLayout=StudioCaptureLayout())

/** In-memory workspace: switching tabs must not discard an in-progress live setup.
 * Stream credentials stay in memory only; audio defaults are saved separately by RekActivity.
 */
internal class LiveStudioDraft(initialModel: String = "Off") {
    val profile = mutableStateOf(LiveProfile.CUSTOM)
    val accounts = StudioAccounts()
    val endpoint = mutableStateOf("")
    val key = mutableStateOf("")
    val audio = mutableStateOf("mix")
    val model = mutableStateOf(initialModel.takeIf { it in setOf("Off", "DF3", "GTCRN") } ?: "Off")
    val shellRequested = mutableStateOf(false)
    val resolution = mutableIntStateOf(720)
    val bitrate = mutableIntStateOf(4)
    val localCopy = mutableStateOf(false)
    val isolatedTracks = mutableStateOf(false)
    val avatarEnabled = mutableStateOf(false)
    val avatarConfig = mutableStateOf(LiveAvatarConfig())
    val avatarAssetsReady = mutableStateOf(false)
    val avatarImporting = mutableStateOf(false)
    val remotePeer = mutableStateOf<String?>(null)
    val remotePlacement = mutableStateOf(LiveLayerPlacement(x = 100f,y = 100f,size = 28f))
    val programPeer = mutableStateOf<String?>(null)
    val chats = StudioMultiChatDraft()
    val remoteControls = mutableStateOf(false)
    val cameraEnabled = mutableStateOf(false)
    val cameraConfig = mutableStateOf(LiveCameraConfig())
    val browserEnabled = mutableStateOf(false)
    val browserUrl = mutableStateOf("")
    val browserPlacement = mutableStateOf(LiveLayerPlacement())
    val micPriority = mutableStateOf("SOLO")
    val micSource = mutableStateOf("MIC")
    val micGain = mutableStateOf(12f)
    val micAgc = mutableStateOf(true)
    val micGate = mutableStateOf("STANDARD")
    val micDenoise = mutableStateOf(100f)
    val voiceMix = mutableStateOf(1f)
    val callMix = mutableStateOf(.65f)
    val gameMix = mutableStateOf(.65f)
    val masterMix = mutableStateOf(1f)
    val controlMode = mutableStateOf("MIX")
    val format = mutableStateOf("AUTO")
    val captureLayout=mutableStateOf(StudioCaptureLayout())
}

@Composable
internal fun LiveStudioPanel(recording: Boolean, pending: Boolean, initialModel: String, t: (String, String) -> String,
    onStart: (LiveRequest) -> Unit, remotePeers: List<CompanionPeer> = emptyList(), draft: LiveStudioDraft? = null,
    page: String = "overview", onPage: (String) -> Unit = {}, companionContent: @Composable (Boolean) -> Unit = {}, offline: Boolean = false, onStop: () -> Unit) {
    val localDraft = remember { LiveStudioDraft(initialModel) }
    val activeDraft = draft ?: localDraft
    val state by RekLiveService.state.collectAsState()
    var profile by activeDraft.profile
    var endpoint by activeDraft.endpoint
    var key by activeDraft.key
    var audio by activeDraft.audio
    var model by activeDraft.model
    val shellStatus by ShizukuBridge.status.collectAsState()
    var shellRequested by activeDraft.shellRequested
    val shellSelected = RecordingAudioMode.useShell(audio,shellRequested,Build.VERSION.SDK_INT>=34)
    var skipShellForSession by remember { mutableStateOf(false) }
    val sessionShell= shellSelected && !skipShellForSession
    val shellReady = !sessionShell || shellStatus == ShizukuBridge.Status.READY
    val audioReady = RecordingAudioMode.valid(audio,offline)
    var resolution by activeDraft.resolution
    var bitrate by activeDraft.bitrate
    var format by activeDraft.format
    var captureLayout by activeDraft.captureLayout
    var localCopy by activeDraft.localCopy
    var isolatedTracks by activeDraft.isolatedTracks
    var avatarEnabled by activeDraft.avatarEnabled
    var avatarConfig by activeDraft.avatarConfig
    var avatarAssetsReady by activeDraft.avatarAssetsReady
    var avatarImporting by activeDraft.avatarImporting
    val avatarReady = !avatarImporting && (!avatarEnabled || avatarAssetsReady)
    var remotePeer by activeDraft.remotePeer
    var remotePlacement by activeDraft.remotePlacement
    var programPeer by activeDraft.programPeer
    val chats=activeDraft.chats
    var remoteControls by activeDraft.remoteControls
    val chatConfig: LiveChatConfig? = if(!offline) chats.config() else null
    val chatReady = offline || !chats.enabled() || chatConfig!=null
    val remoteReady = offline || ((remotePeer == null || remotePeers.any { it.id == remotePeer && it.cameraAllowed }) &&
        (programPeer == null || remotePeers.any { it.id == programPeer }))
    var cameraEnabled by activeDraft.cameraEnabled
    var cameraConfig by activeDraft.cameraConfig
    var browserEnabled by activeDraft.browserEnabled
    var browserUrl by activeDraft.browserUrl
    var browserPlacement by activeDraft.browserPlacement
    val browserConfig = remember(browserEnabled, browserUrl, browserPlacement) {
        if (browserEnabled) LiveBrowserConfig.parse(browserUrl, browserPlacement.x, browserPlacement.y,
            browserPlacement.size, browserPlacement.keyGreen, browserPlacement.opacity) else null
    }
    val browserReady = !browserEnabled || browserConfig != null
    var confirm by remember { mutableStateOf(false) }
    val dest = remember(endpoint, key) { LiveDestination.parse(endpoint, key) }
    val busy = state.busy || pending
    val configuration = LocalConfiguration.current
    val context = LocalContext.current
    val displaySize = remember(configuration.orientation, configuration.screenWidthDp, configuration.screenHeightDp) {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (context.getSystemService(android.content.Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        metrics.widthPixels.coerceAtLeast(1) to metrics.heightPixels.coerceAtLeast(1)
    }
    val canvasSize = if (state.busy && state.sceneWidth > 0 && state.sceneHeight > 0) state.sceneWidth to state.sceneHeight
        else VideoResolution.liveDimensions(displaySize.first, displaySize.second, resolution, format)
    val editorStatus = if (state.busy) state else state.copy(sceneWidth = canvasSize.first, sceneHeight = canvasSize.second, offline = offline)
    val editable = !busy && !recording
    val modelTrackingRequested = remember(context,page,busy) {
        runCatching { StudioProjects.load(context).any { scene ->
            scene.layers.any { it.visible && it.source==StudioSource.AVATAR3D && it.modelTracking }
        } }.getOrDefault(false)
    }
    val track3D = modelTrackingRequested && !cameraEnabled && !(avatarEnabled && avatarConfig.tracking) && Build.VERSION.SDK_INT >= 30
    val externalLayers = buildSet {
        if (if (state.busy) state.avatarStatus != "off" else avatarEnabled) add(LiveEditorSource.AVATAR)
        if (if (state.busy) state.cameraStatus != "off" else cameraEnabled) add(LiveEditorSource.CAMERA)
        if (if (state.busy) state.browserStatus != "off" else browserEnabled) add(LiveEditorSource.WEB)
        if (if (state.busy) state.remoteStatus != "off" else remotePeer != null) add(LiveEditorSource.REMOTE)
    }
    val editorOpen = page == "scenes" || page == "sources" || page == "layers"
    val externalContent: @Composable (LiveEditorSource) -> Unit = { source ->
        if (state.busy) {
            when (source) {
                LiveEditorSource.AVATAR -> LiveAvatarRuntimePanel(state,t)
                LiveEditorSource.CAMERA -> LiveCameraRuntimePanel(state,t)
                LiveEditorSource.WEB -> LiveBrowserRuntimePanel(state,t)
                LiveEditorSource.REMOTE -> LiveRemoteCameraRuntimePanel(state,t)
                else -> Unit
            }
        } else {
            when (source) {
                LiveEditorSource.AVATAR -> {
                    LiveAvatarSetup(avatarEnabled, avatarConfig, !busy && !recording, audio != "device",
                        { avatarEnabled = it; if (it && avatarConfig.tracking) cameraEnabled = false },
                        { avatarConfig = it; if (avatarEnabled && it.tracking) cameraEnabled = false },
                        { avatarAssetsReady = it }, { avatarImporting = it }, t)
                }
                LiveEditorSource.CAMERA -> {
                    LiveCameraSetup(cameraEnabled, cameraConfig, !busy && !recording && !(avatarEnabled && avatarConfig.tracking),
                        { cameraEnabled = it }, { cameraConfig = it }, t)
                    if (avatarEnabled && avatarConfig.tracking)
                        Text(t("A câmera está reservada ao rastreamento do avatar.", "The camera is reserved for avatar tracking."),
                            color = Rek.Sub, fontSize = 12.sp)
                }
                LiveEditorSource.WEB -> {
                    LiveBrowserSetup(browserEnabled, browserUrl, browserPlacement, !busy && !recording,
                        { browserEnabled = it }, { browserUrl = it }, { browserPlacement = it }, t)
                }
                LiveEditorSource.REMOTE -> {
                    LiveRemoteCameraSetup(remotePeers.filter { it.cameraAllowed },remotePeer,remotePlacement,!busy && !recording,
                        { remotePeer = it },{ remotePlacement = it },t)
                    if (!offline && remotePeers.none { it.cameraAllowed }) ActionButton(t("Abrir Companion","Open Companion"), Modifier.fillMaxWidth(), enabled = editable) { onPage("companion") }
                }
                else -> Unit
            }
        }
    }
    val pageTitle = when (page) {
        "destination" -> t("Destino","Destination")
        "format" -> t("Formato e qualidade","Format and quality")
        "capture" -> t("Enquadramento da tela","Screen framing")
        "scenes" -> t("Editor de cenas","Scene editor")
        "sources" -> t("Fontes e camadas","Sources and layers")
        "audio" -> t("Áudio e mixer","Audio and mixer")
        "companion" -> "Companion"
        "chat" -> t("Chat da live","Live chat")
        "files" -> t("Arquivos","Files")
        else -> if (offline) t("Gravação Studio","Studio recording") else "Live Studio"
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Rek.Card)
        .border(1.dp, if (state.phase == "live") Rek.Primary else Rek.Line, RoundedCornerShape(20.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (page != "overview") TextButton(onClick = { onPage("overview") }, enabled = !avatarImporting) { Text("‹") }
            Text(pageTitle, color = Rek.Text, fontWeight = FontWeight.Bold, fontSize = 22.sp, modifier = Modifier.weight(1f))
            if (state.phase == "live") StatusPill(if (offline) "REC" else "LIVE", Rek.Red) else Badge("BETA", Rek.Accent)
        }
        // Keep Companion composed even when its UI is hidden, so changing pages
        // does not close a paired host before the live handoff.
        if (!offline) companionContent(page == "companion" && !state.busy)
        if (state.busy) {
            Text(if (offline) t("Arquivo MP4 local","Local MP4 file") else state.host.orEmpty(), color = Rek.Sub, fontSize = 13.sp)
            Text(when (state.phase) {
                "live" -> if (offline) t("Gravando composição","Recording composition") else t("Transmissão conectada", "Broadcast connected")
                "stopping" -> t("Encerrando…", "Stopping…")
                else -> t("Conectando…", "Connecting…")
            }, fontSize = 16.sp, color = Rek.Text)
            if (state.phase == "live") {
                if (!offline) Text((state.bitrate / 1000).toString() + " kbps", color = Rek.Accent, fontSize = 14.sp)
                if (state.localCopy && !offline) Badge(t("Gravando cópia local", "Recording local copy"), Rek.Green)
                when (page) {
                    "overview" -> {
                        LiveCanvasPreview(canvasSize, t, state.scene, active = true)
                        LiveWorkspaceMenu(t, true, false, onPage, offline)
                    }
                    "scenes", "sources", "layers" -> Unit
                    "companion" -> {
                        LiveRemoteCameraRuntimePanel(state,t)
                        LiveProgramRuntimePanel(state,t)
                        LiveChatRuntimePanel(state,t)
                        LiveControlRuntimePanel(state,t)
                    }
                    "chat" -> {
                        LiveChatRuntimePanel(state,t)
                        if(state.chatStatus=="off") Text(t("Chat desligado. Configure antes da próxima transmissão.","Chat is off. Configure before the next broadcast."),color=Rek.Sub,fontSize=12.sp)
                    }
                    "files" -> LiveTracksStatusPanel(state,t)
                    "capture" -> {
                        LiveCanvasPreview(canvasSize,t,state.scene,active=true)
                        StudioCapturePanel(state.captureLayout,true,t){layout->
                            captureLayout=layout
                            RekLiveService.setCaptureLayout(layout)
                        }
                        Text(t("Os ajustes alteram a saída do vídeo em tempo real. Para mudar a resolução ou proporção do arquivo, encerre e reinicie a captura.","These controls change video output in real time. Stop and restart capture to change file resolution or aspect ratio."),color=Rek.Sub,fontSize=12.sp)
                    }
                    "audio" -> {
                        SectionTitle(if(offline)t("Áudio da gravação","Recording audio") else t("Áudio da transmissão", "Broadcast audio"))
                        if(state.audio=="none") Text(t("Gravação sem áudio. Nenhum microfone ou áudio interno está sendo capturado.","Silent recording. No microphone or device audio is being captured."),color=Rek.Sub,fontSize=13.sp)
                        else {
                        if (state.audio != "mic") LiveVolumeModeSelector(state.controlMode, true, t) {
                            activeDraft.controlMode.value = it; RekLiveService.setControlMode(it)
                        }
                        val basic = state.controlMode == "BASIC"
                        if (state.audio != "device") {
                            LiveChannel(t("Minha voz", "My voice"), state.voicePeakDb, state.voiceGain, state.voiceMuted, t,
                                { activeDraft.voiceMix.value=it; RekLiveService.setChannelGain(true, it) }, { RekLiveService.setChannelMute(true, !state.voiceMuted) }, mixerEnabled = !basic)
                            if (state.aiModel != "Off") Badge(state.aiModel, Rek.Accent)
                            state.micIssue?.let { issue -> Text(if (issue == "silenced")
                                t("Microfone silenciado pelo Android.", "Microphone silenced by Android.")
                                else t("Microfone indisponível.", "Microphone unavailable."), color = Rek.Amber, fontSize = 12.sp) }
                        }
                        if (state.advanced) Badge(if (state.splitCall) t("Shizuku · separado", "Shizuku · split")
                            else t("Shizuku · combinado", "Shizuku · combined"), Rek.Accent)
                        if (state.audio != "mic") {
                            val gameLabel = if (state.advanced && !state.splitCall) t("Jogo + mídia + call", "Game + media + call")
                                else t("Jogo / mídia", "Game / media")
                            LiveChannel(gameLabel, state.gamePeakDb, state.gameGain, state.gameMuted, t,
                                { activeDraft.gameMix.value=it; RekLiveService.setChannelGain(false, it) }, { RekLiveService.setChannelMute(false, !state.gameMuted) }, mixerEnabled = !basic)
                        }
                        if (state.splitCall) {
                            LiveChannel(t("Call", "Call"), state.callPeakDb, state.callGain, state.callMuted, t,
                                { activeDraft.callMix.value=it; RekLiveService.setCallGain(it) }, { RekLiveService.setCallMute(!state.callMuted) }, mixerEnabled = !basic)
                        }
                        Meter(t("Saída master", "Master output"), state.peakDb, if (state.clipping) Rek.Red else Rek.Green,
                            if (state.muted) t("Mutado", "Muted") else if (state.clipping) "CLIP" else null)
                        if (!basic) Level(if(offline)t("Volume geral da gravação","Recording master volume") else t("Volume da live", "Live volume"), (state.gain * 100).toInt().toString() + "%", state.gain, 0f..1.5f) {
                            activeDraft.masterMix.value=it
                            RekLiveService.setGain(it)
                        }
                        ActionButton(if (state.muted) t("Ativar áudio", "Unmute audio") else t("Mutar áudio", "Mute audio"),
                            Modifier.fillMaxWidth(), primary = state.muted) { RekLiveService.setMuted(!state.muted) }
                        }
                    }
                    else -> Text(t("Ajuste o destino e o formato antes de iniciar a próxima live.",
                        "Set the destination and format before starting the next broadcast."), color = Rek.Sub, fontSize = 12.sp)
                }
            }
            ActionButton(if (offline) t("Encerrar gravação","End recording") else t("Encerrar transmissão", "End broadcast"), Modifier.fillMaxWidth(), primary = true,
                enabled = state.phase != "stopping", onClick = onStop)
        } else {
            if (recording) Text(t("Encerre a gravação atual antes de transmitir.", "Stop the current recording before streaming."), color = Rek.Amber, fontSize = 13.sp)
            when (page) {
                "overview" -> {
                    LiveCanvasPreview(canvasSize, t)
                    Text((if (offline) "MP4" else profile.label) + "  ·  " + resolution + "p  ·  " + bitrate + " Mbps", color = Rek.Sub, fontSize = 13.sp)
                    if(offline) {
                        Text(when(audio){"mix"->t("Áudio: voz + jogo/call","Audio: voice + game/call");"mic"->t("Áudio: só voz","Audio: voice only");"device"->t("Áudio: só jogo/call","Audio: game/call only");else->t("Somente vídeo · sem áudio","Video only · no audio")},color=Rek.Sub,fontSize=13.sp)
                        if(audio=="none") TextButton(onClick={onPage("audio")}) {Text(t("Adicionar áudio","Add audio"))}
                        Text(t("Microfone e mixer usam os ajustes da gravação clássica.","Microphone and mixer use Classic recording settings."),color=Rek.Sub,fontSize=12.sp)
                    }
                    if (!offline && dest == null) Text(t("Configure o destino para liberar a transmissão.","Configure a destination to enable streaming."), color = Rek.Sub, fontSize = 12.sp)
                    // Never leave a disabled Start button with no explanation.
                    if(!busy && !recording) {
                        if(shellSelected && (shellStatus!=ShizukuBridge.Status.READY || (offline&&state.message in setOf("shizuku_capture","shizuku_unavailable")))) {
                            Text(t("O Shizuku está indisponível ou falhou. Você pode gravar sem ele nesta sessão; a preferência compartilhada será preservada.","Shizuku is unavailable or failed. You can record without it for this session; the shared preference is preserved."),color=Rek.Amber,fontSize=12.sp)
                            if(shellStatus==ShizukuBridge.Status.NEEDS_PERMISSION) ActionButton(t("Autorizar Shizuku","Authorize Shizuku"),Modifier.fillMaxWidth()){ShizukuBridge.requestPermission()}
                            if(offline) ActionButton(t("Gravar sem Shizuku desta vez","Record without Shizuku this time"),Modifier.fillMaxWidth(),enabled=audioReady&&browserReady&&avatarReady){skipShellForSession=true;confirm=true}
                            TextButton(onClick={onPage("audio")}) {Text(t("Revisar áudio e Shizuku","Review audio and Shizuku"))}
                        }
                        if(!avatarReady) {
                            Text(if(avatarImporting)t("Aguarde a importação do avatar.","Wait for avatar import.") else t("O avatar ativado não possui arquivos válidos.","The enabled avatar has no valid assets."),color=Rek.Amber,fontSize=12.sp)
                            if(!avatarImporting) TextButton(onClick={avatarEnabled=false}){Text(t("Desativar avatar 2D","Disable 2D avatar"))}
                        }
                        if(!browserReady) {
                            Text(t("A fonte Web está sem uma URL válida.","The browser source has no valid URL."),color=Rek.Amber,fontSize=12.sp)
                            TextButton(onClick={browserEnabled=false}){Text(t("Desativar fonte Web","Disable browser source"))}
                        }
                        if(!remoteReady) TextButton(onClick={onPage("companion")}){Text(t("Revisar conexão Companion","Review Companion connection"))}
                        if(!chatReady) TextButton(onClick={onPage("chat")}){Text(t("Revisar chat","Review chat"))}
                    }
                    ActionButton(if (pending) t("Aguardando permissão…", "Waiting for permission…") else if (offline) t("Iniciar gravação Studio","Start Studio recording") else t("Iniciar transmissão", "Start broadcast"),
                        Modifier.fillMaxWidth(), primary = true, enabled = (offline || dest != null) && audioReady && !busy && !recording && shellReady && browserReady && avatarReady && remoteReady && chatReady) { skipShellForSession=false;confirm = true }
                    LiveWorkspaceMenu(t, false, avatarImporting, onPage, offline)
                }
                "destination" -> {
                    Text(t("Use a URL e a chave de transmissão fornecidas pela plataforma. RTMPS é recomendado.",
                        "Use the ingest URL and stream key from your platform. RTMPS is recommended."), color = Rek.Sub, fontSize = 13.sp)
                    SectionTitle(t("Plataforma", "Platform"))
                    SelectBox(LiveProfile.values().map { it to it.label }, profile, !busy && !recording) {
                        profile = it
                        resolution = it.resolution
                        bitrate = it.bitrate
                        endpoint = ""
                        key = ""
                        if(it.portrait) format = "PORTRAIT"
                    }
                    if(profile in StudioAccounts.PROFILES) {
                        StudioAccountPanel(activeDraft.accounts,profile,resolution,!busy&&!recording,t) { target ->
                            endpoint=target.endpoint;key=target.key
                        }
                    }
                    if (profile == LiveProfile.TIKTOK || profile == LiveProfile.INSTAGRAM) Text(
                        t("Requer acesso a um servidor/chave de transmissão externa. Use o telefone na vertical antes de iniciar.",
                            "Requires external streaming URL/key access. Hold your phone vertically before starting."),
                        color = Rek.Amber, fontSize = 12.sp)
                    else if (profile != LiveProfile.CUSTOM) Text(
                        t("Copie a URL e a chave no painel da sua conta. Perfil inicial ajustável.",
                            "Copy URL and key from your account dashboard. Adjustable starting profile."),
                        color = Rek.Sub, fontSize = 12.sp)
                    OutlinedTextField(value = endpoint, onValueChange = { endpoint = it.take(300) }, label = { Text(t("URL do servidor", "Server URL")) },
                        placeholder = { Text("rtmps://…/live") }, singleLine = true, enabled = !busy && !recording, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    OutlinedTextField(value = key, onValueChange = { key = it.take(512) }, label = { Text(t("Chave da live", "Stream key")) },
                        singleLine = true, visualTransformation = PasswordVisualTransformation(), enabled = !busy && !recording, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                    if (dest != null && !dest.secure) Text(t("RTMP sem criptografia: sua chave e mídia passam pela rede sem TLS.",
                        "Unencrypted RTMP: your key and media travel without TLS."), color = Rek.Amber, fontSize = 12.sp)
                }
                "format" -> {
                    LiveCanvasPreview(canvasSize,t)
                    SectionTitle(if (offline) t("Proporção da gravação","Recording aspect ratio") else t("Proporção da transmissão","Broadcast aspect ratio"))
                    SelectBox(listOf("AUTO" to t("Automática · formato da tela","Auto · display aspect"), "LANDSCAPE" to t("16:9 · Deitado","16:9 · Landscape"), "PORTRAIT" to t("9:16 · Em pé","9:16 · Portrait"), "SQUARE" to t("1:1 · Quadrado","1:1 · Square")), format, editable) { format = it }
                    Text(t("Escolha a proporção do arquivo. O enquadramento da captura é independente e pode ser ajustado durante a gravação.",
                        "Choose the file aspect ratio. Screen framing is independent and can be adjusted during recording."), color = Rek.Sub, fontSize = 12.sp)
                    ActionButton(t("Ajustar enquadramento da tela","Adjust screen framing"),Modifier.fillMaxWidth(),enabled=editable){onPage("capture")}
                    SectionTitle(t("Qualidade", "Quality"))
                    Segmented(listOf(480 to "480p", 720 to "720p", 1080 to "1080p"), resolution, !busy && !recording) {
                        resolution = it; bitrate = profile.bitrateFor(it)
                    }
                    Level(t("Bitrate", "Bitrate"), bitrate.toString() + " Mbps", bitrate.toFloat(), 2f..profile.maxBitrate.toFloat(),
                        enabled = !busy && !recording, steps = profile.maxBitrate - 3) { bitrate = it.toInt() }
                    Text("H.264 · AAC · 30 FPS", color = Rek.Sub, fontSize = 12.sp)
                    Text(t("Resolução aumenta a nitidez. Bitrate maior aumenta a qualidade e o tamanho do vídeo. O Studio usa seu próprio formato de saída.","Resolution increases detail. Higher bitrate improves quality and increases file size. Studio uses its own output format."),color=Rek.Sub,fontSize=12.sp)
                }
                "capture" -> {
                    LiveCanvasPreview(canvasSize,t)
                    StudioCapturePanel(captureLayout,editable,t){captureLayout=it}
                    Text(t("A prévia de enquadramento é um guia antes de iniciar. Durante a captura, você verá o resultado real.","Before capture this is a framing guide. During capture you see the real output."),color=Rek.Sub,fontSize=12.sp)
                }
                "audio" -> {
                    SectionTitle(t("O que gravar no áudio", "Audio sources"))
                    Text(if(offline)t("Sua seleção também vale na gravação clássica. Voz é seu microfone; jogo é o áudio interno do aparelho.","Your selection also applies to Classic. Voice is your microphone; game is device audio.") else t("Escolha o áudio enviado para a live.","Choose the audio sent to the broadcast."),color=Rek.Sub,fontSize=12.sp)
                    SelectBox(listOf("mix" to t("Voz + jogo", "Voice + game"), "mic" to t("Só microfone", "Microphone only"),
                        "device" to t("Só jogo", "Device audio only")) + if(offline)listOf("none" to t("Somente vídeo (sem áudio)","Video only (no audio)")) else emptyList(), audio, !busy && !recording) { audio = it }
                    if (audio == "none") Text(t("Somente vídeo: o microfone, o áudio interno e o áudio de mídias não serão gravados.","Video only: microphone, device and media audio will not be recorded."),color=Rek.Sub,fontSize=12.sp)
                    if (audio != "mic" && audio != "none") {
                        Toggle(t("Incluir áudio de calls (Shizuku)", "Include call audio (Shizuku)"),
                            t("Android 14+. Capture só com autorização dos participantes. A separação depende do dispositivo.",
                                "Android 14+. Capture only with participants' consent. Separation depends on the device."),
                            shellSelected, !busy && !recording && Build.VERSION.SDK_INT >= 34) { shellRequested = it }
                        if (shellSelected && !shellReady) {
                            Text(t("Shizuku precisa estar iniciado e autorizado.", "Shizuku must be running and authorized."),
                                color = Rek.Amber, fontSize = 13.sp)
                            if (shellStatus == ShizukuBridge.Status.NEEDS_PERMISSION)
                                ActionButton(t("Autorizar Shizuku", "Authorize Shizuku"), Modifier.fillMaxWidth()) { ShizukuBridge.requestPermission() }
                        }
                    }
                    if(audio != "none") LiveAudioSetup(activeDraft, audio, shellSelected, !busy && !recording, t, offline)
                    Text(t("Beta: Shizuku pode separar call e jogo quando o aparelho permite; caso contrário, usa um canal combinado.",
                        "Beta: Shizuku can separate call and game on compatible devices; otherwise they share a channel."), color = Rek.Sub, fontSize = 12.sp)
                }
                "files" -> {
                    if (!offline) Toggle(t("Salvar cópia local", "Save local copy"), t("MP4 da transmissão no REK.", "Stream MP4 in REK."), localCopy, !busy && !recording) { localCopy = it; if (!it) isolatedTracks = false }
                    Toggle(t("Salvar faixas independentes","Save isolated tracks"),
                        t("WAV de voz, jogo/mídia e call quando disponível. Antes do ganho do mixer, respeita mutes. Só com consentimento.",
                            "Voice, game/media and call WAVs when available. Pre-fader, respects mutes. Consent required."),
                        isolatedTracks,(offline || localCopy) && audio!="none" && !busy && !recording) { isolatedTracks = it }
                    LiveTracksExportPanel(state,!busy && !recording,t)
                }
                "scenes", "sources", "layers" -> Unit
                "chat" -> if(!offline) {
                    StudioMultiChatSetup(chats,!busy && !recording,programPeer!=null,t)
                    Text(t("Mensagens públicas de terceiros podem aparecer na gravação/transmissão quando uma camada de chat estiver visível. Modere o chat na plataforma.","Public messages from other users may appear in the recording/broadcast when a chat layer is visible. Moderate chat on the platform."),color=Rek.Amber,fontSize=12.sp)
                }
                "companion" -> {
                    LiveRemoteCameraSetup(remotePeers.filter { it.cameraAllowed },remotePeer,remotePlacement,!busy && !recording,
                        { remotePeer = it },{ remotePlacement = it },t)
                    LiveProgramSetup(remotePeers,programPeer,!busy && !recording,{
                        programPeer = it
                        if (it == null) remoteControls = false
                    },t)
                    Toggle(t("Controle remoto da live","Remote broadcast control"),
                        t("Permitir ao Companion do monitor trocar cenas salvas e controlar o mute master. Revogável no host.",
                            "Allow the monitor Companion to switch saved scenes and control master mute. Revocable on host."),
                        remoteControls,!busy && !recording && programPeer != null) { remoteControls = it }
                }
            }
            state.message?.let { code ->
                Text(when (code) {
                    "saved" -> t("Cópia salva na galeria do REK.", "Copy saved in REK gallery.")
                    "auth" -> t("O servidor recusou a autorização.", "Server authorization failed.")
                    "connection", "disconnected", "timeout" -> if(offline)t("A captura foi encerrada ou não produziu vídeo a tempo. Tente 720p/30 FPS e confira as permissões.","Capture stopped or did not produce video in time. Try 720p/30 FPS and check permissions.") else t("Conexão encerrada ou indisponível.", "Connection ended or unavailable.")
                    "projection" -> t("Captura de tela cancelada ou encerrada pelo Android. Autorize novamente.","Screen capture cancelled or stopped by Android. Authorize it again.")
                    "permission_audio" -> t("Permita áudio/microfone nas configurações do REK, ou selecione Somente vídeo.","Allow audio/microphone in REK settings, or select Video only.")
                    "permission_camera" -> t("Permita a câmera ou desative as fontes que a utilizam.","Allow camera or disable camera sources.")
                    "video_setup" -> t("O encoder de vídeo não aceitou o formato. Tente 720p e formato automático.","Video encoder rejected the format. Try 720p and Auto.")
                    "audio_setup" -> t("Não foi possível preparar o áudio. Verifique a fonte e se outro app está usando o microfone.","Could not prepare audio. Check the source and other apps using the microphone.")
                    "record_setup" -> t("Não foi possível iniciar o arquivo MP4. Verifique o armazenamento e as permissões de captura.","Could not start the MP4 file. Check storage and capture permissions.")
                    "remote_unavailable" -> t("Câmera remota desconectada. Pareie novamente ou desative a fonte.","Remote camera disconnected. Pair again or disable the source.")
                    "shizuku_unavailable" -> t("Shizuku indisponível. Ative e autorize ou use a captura normal.", "Shizuku unavailable. Start and authorize it or use normal capture.")
                    "shizuku_capture" -> t("Não foi possível capturar calls neste aparelho. Revise o Shizuku ou use o modo normal.",
                        "Unable to capture calls on this device. Check Shizuku or use normal mode.")
                    else -> if(offline)t("Não foi possível iniciar a gravação. Revise permissões, áudio e qualidade.","Unable to start recording. Check permissions, audio and quality.") else t("Não foi possível iniciar. Revise a qualidade, permissões e destino.", "Unable to start. Check quality, permissions and destination.")
                }, color = if (code == "saved") Rek.Green else Rek.Amber, fontSize = 13.sp)
            }

        }
    }
    if (editorOpen && (!state.busy || state.phase == "live")) {
        LiveScenePanel(editorStatus, editable || state.phase == "live", t, externalLayers, avatarImporting,
            initialPanel = if (page == "scenes") "" else page, onExit = { onPage("overview") }, externalContent = externalContent, onChatSetup = { onPage("chat") },onCaptureSetup={onPage("capture")})
    }
    if (confirm && (offline || dest != null) && audioReady && !busy && shellReady && browserReady && avatarReady && remoteReady && chatReady) {
        AlertDialog(onDismissRequest = { confirm = false;skipShellForSession=false }, title = { Text(if (offline) t("Iniciar gravação Studio?","Start Studio recording?") else t("Iniciar transmissão?", "Start broadcast?")) },
            text = { Text((if (offline) t("Sua tela e áudio serão gravados em MP4 no aparelho, sem conexão RTMP","Your screen and audio will be recorded to local MP4, without RTMP") else t("Sua tela e a fonte de áudio escolhida serão enviadas a ", "Your screen and selected audio will be sent to ") + dest?.host.orEmpty()) +
                t(". Avise outras pessoas e não exiba dados privados.", ". Tell other people and avoid showing private information.") +
                (if (sessionShell) t(" A captura incluirá áudio de calls; confirme que todos os participantes autorizaram.",
                    " Capture includes call audio; confirm that all participants have consented.") else if(skipShellForSession)t(" Nesta sessão o Shizuku ficará desligado; suas preferências não serão alteradas."," Shizuku is disabled for this session only; your preferences will not change.") else "") +
                (if(audio=="none")t(" O MP4 terá somente vídeo, sem faixa de áudio."," The MP4 will be video only, with no audio track.") else "") +
                (if (avatarEnabled) t(" O avatar também fará parte do vídeo.",
                    " The avatar will also appear in the video.") else "") +
                (if (avatarEnabled && avatarConfig.tracking) t(" A câmera frontal será usada para rastreamento local; apenas o avatar será composto.",
                    " The front camera is used for local tracking; only the avatar is composited.") else "") +
                (if(track3D) t(" A câmera frontal será usada durante a sessão para movimento 3D local. As imagens do rastreador não são gravadas nem enviadas.",
                    " The front camera will be used during the session for local 3D motion. Tracking images are not recorded or transmitted.")
                    else if(modelTrackingRequested) t(" O movimento 3D por câmera está indisponível nesta configuração (Facecam, rastreamento 2D ou versão do Android).",
                    " Camera-driven 3D motion is unavailable with this setup (Facecam, 2D tracking or Android version).") else "") +
                (if (cameraEnabled && Build.VERSION.SDK_INT >= 30) t(" A imagem da câmera escolhida também será transmitida.",
                    " The selected camera video will also be broadcast.") else "") +
                (if (remotePeer != null) t(" O vídeo autorizado do Companion também será transmitido.",
                    " Authorized Companion video will also be broadcast.") else "") +
                (if (programPeer != null) t(" A composição da live, inclusive informações privadas visíveis, será compartilhada com o Companion escolhido.",
                    " The live composition, including any visible private information, will be shared with the selected Companion.") else "") +
                (if (isolatedTracks && (offline || localCopy)) t(" As faixas de áudio também serão salvas localmente; confirme o consentimento dos participantes.",
                    " Isolated audio tracks will also be saved locally; confirm participants' consent.") else "") +
                (if (chatConfig != null) t(" O chat público será lido e poderá aparecer no vídeo quando a camada Chat estiver visível.",
                    " Public chat will be read and may appear in the video when the Chat layer is visible.") else "") +
                (if (chatConfig != null && programPeer != null) t(" O chat também será compartilhado com o Companion do monitor.",
                    " Chat will also be shared with the monitor Companion.") else "") +
                (if (remoteControls && programPeer != null) t(" O Companion poderá trocar cenas e alterar o mute master.",
                    " The Companion may switch scenes and change master mute.") else "") +
                (if (remotePeer != null || programPeer != null) t(" As outras conexões Companion serão encerradas.",
                    " Other Companion connections will be closed.") else "") +
                (if (browserConfig != null) t(" O widget externo também aparecerá no vídeo. Use apenas fontes confiáveis, sem dados privados.",
                    " The external widget will also appear in the video. Use only trusted sources without private data.") else "") +
                (if (offline || dest?.secure == true) "" else t(" A conexão não é criptografada.", " The connection is unencrypted."))) },
            confirmButton = { TextButton(onClick = {
                confirm = false
                val request = LiveRequest(if (offline) "" else endpoint, if (offline) "" else key, audio, resolution, bitrate, offline || localCopy, model, sessionShell, browserConfig,
                    cameraConfig.takeIf { cameraEnabled && !(avatarEnabled && avatarConfig.tracking) && Build.VERSION.SDK_INT >= 30 },
                    avatarConfig.sanitized().takeIf { avatarEnabled },remotePeer.takeUnless{offline},remotePlacement.sanitized(),programPeer.takeUnless{offline},chatConfig,!offline&&remoteControls && programPeer != null,(offline || localCopy) && isolatedTracks&&audio!="none",format,offline,track3D,captureLayout)
                skipShellForSession=false
                key = ""
                browserUrl = ""
                browserEnabled = false
                remotePeer = null
                programPeer = null
                chats.clear()
                remoteControls = false
                onStart(request)
            }) { Text(t("Continuar", "Continue")) } },
            dismissButton = { TextButton(onClick = { confirm = false;skipShellForSession=false }) { Text(t("Cancelar", "Cancel")) } })
    }
}

@Composable
private fun LiveChannel(label: String, peak: Float?, gain: Float, muted: Boolean,
    t: (String, String) -> String, onGain: (Float) -> Unit, onMute: () -> Unit, mixerEnabled: Boolean = true) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Rek.CardHigh)
        .border(1.dp, Rek.Line, RoundedCornerShape(14.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Meter(label, if (muted) null else peak, Rek.Green, if (muted) t("Mutado", "Muted") else null)
        if (mixerEnabled) {
            Level(t("Volume", "Volume"), (gain * 100).toInt().toString() + "%", gain, 0f..1.5f, onChange = onGain)
            ActionButton(if (muted) t("Ativar canal", "Unmute channel") else t("Mutar canal", "Mute channel"),
                Modifier.fillMaxWidth(), primary = muted, onClick = onMute)
        }
    }
}

/** Only controls supported by the real live audio pipeline. No recording service mutations. */
@Composable
private fun LiveAudioSetup(d: LiveStudioDraft, audio: String, shell: Boolean, enabled: Boolean, t: (String,String) -> String, offline: Boolean = false) {
    fun pct(v: Float) = "${(v * 100).toInt()}%"
    if (audio != "device") {
        Drawer("live-mic", if(offline) t("Microfone da gravação","Recording microphone") else t("Microfone da live", "Live microphone"), d.micPriority.value + " · " + d.model.value) {
            SectionTitle(t("Prioridade do microfone", "Microphone priority"))
            Segmented(listOf("SOLO" to "Solo", "CALL" to "Call"), d.micPriority.value, enabled) { d.micPriority.value = it }
            Text(t("Solo: rota normal. Call: solicita o microfone interno em rotas compatíveis para preservar a call. O Android pode recusar o compartilhamento.",
                "Solo: normal route. Call: requests the built-in mic on compatible routes to preserve the call. Android may refuse sharing."), color = Rek.Sub, fontSize = 12.sp)
            if (audio == "mic") Text(t("Na live só de voz, o encoder controla a rota e não permite fixar o dispositivo.",
                "In voice-only live, the encoder controls routing and cannot pin the input device."), color = Rek.Amber, fontSize = 12.sp)
            SectionTitle(t("Fonte do microfone", "Microphone source"))
            SelectBox(listOf("MIC" to "MIC", "DEFAULT" to t("Padrão","Default"), "VOICE_RECOGNITION" to "VR",
                "UNPROCESSED" to "RAW", "CAMCORDER" to "CAM", "VOICE_COMMUNICATION" to "CALL"), d.micSource.value, enabled) { d.micSource.value = it }
            Level(t("Sensibilidade do mic","Mic sensitivity"), "+${d.micGain.value.toInt()} dB", d.micGain.value, 0f..30f, enabled) { d.micGain.value = it }
            Toggle(t("Ganho automático", "Automatic gain"), t("Equilibra a intensidade da fala.", "Balances speech levels."), d.micAgc.value, enabled) { d.micAgc.value = it }
            SectionTitle(t("Redução de ruído (IA)", "Noise reduction (AI)"))
            Segmented(listOf("Off" to t("Desligada", "Off"), "DF3" to "DeepFilter", "GTCRN" to "GTCRN"), d.model.value, enabled) { d.model.value = it }
            if (d.model.value != "Off") Level(t("Força da redução","Reduction strength"), pct(d.micDenoise.value / 100f), d.micDenoise.value, 0f..100f, enabled) { d.micDenoise.value = it }
            SectionTitle(t("Gate de ruído","Noise gate"))
            Segmented(listOf("OFF" to t("Desligado","Off"), "LIGHT" to t("Leve","Light"), "STANDARD" to t("Padrão","Standard"), "STRONG" to t("Forte","Strong")), d.micGate.value, enabled) { d.micGate.value = it }
        }
    }
    Drawer("live-volumes", if(offline) t("Volumes da gravação","Recording volumes") else t("Volumes da live","Live volumes"), if(offline) t("Compartilhados com a gravação clássica","Shared with Classic recording") else t("Independentes da gravação","Independent from recording")) {
        if (audio != "mic") LiveVolumeModeSelector(d.controlMode.value, enabled, t) { d.controlMode.value = it }
        if (audio == "mic" || d.controlMode.value != "BASIC") {
        if (audio != "device") Level(t("Sua voz","Your voice"), pct(d.voiceMix.value), d.voiceMix.value, 0f..1.5f, enabled) { d.voiceMix.value = it }
        if (audio != "mic") {
            Level(t("Jogo / mídia","Game / media"), pct(d.gameMix.value), d.gameMix.value, 0f..1.5f, enabled) { d.gameMix.value = it }
            if (shell) Level(t("Call (quando separada)","Call (when split)"), pct(d.callMix.value), d.callMix.value, 0f..1.5f, enabled) { d.callMix.value = it }
        }
        Level(if(offline) t("Volume geral da gravação","Recording master volume") else t("Volume geral da live","Live master volume"), pct(d.masterMix.value), d.masterMix.value, 0f..1.5f, enabled) { d.masterMix.value = it }
        }
        Text(if(offline) t("Os ajustes de áudio valem para os dois modos de gravação.","Audio settings apply to both recording modes.") else t("Esses valores são usados ao iniciar a live. O mixer da gravação permanece separado.",
            "These values are used at broadcast start. Recording mixer settings remain separate."), color = Rek.Sub, fontSize = 12.sp)
    }
}

@Composable
private fun LiveVolumeModeSelector(mode: String, enabled: Boolean, t: (String,String) -> String, onChange: (String) -> Unit) {
    SectionTitle(t("Controle de volume", "Volume control"))
    Segmented(listOf("BASIC" to t("Básico","Basic"), "MIX" to "Mixer", "ADVANCED" to t("Avançado","Advanced")), mode, enabled, onChange)
    Text(when (mode) {
        "BASIC" -> t("Só os botões do celular ajustam os canais de mídia e call a partir dos volumes salvos. Mixer desativado. Zero silencia.",
            "Only phone buttons adjust media and call relative to saved levels. Mixer disabled. Zero mutes.")
        "ADVANCED" -> t("Botões do celular e mixer multiplicam os volumes. O volume ao entrar no modo é a referência.",
            "Phone buttons and mixer multiply gains. Volume on entering the mode is the reference.")
        else -> t("Só os controles internos ajustam os ganhos do mixer; os botões do celular não aplicam ganho adicional.",
            "Only internal controls set mixer gains; phone buttons do not apply additional gain.")
    }, color = Rek.Sub, fontSize = 12.sp)
    if (mode != "MIX") Text(t("Sem faixa de call separada, jogo e call seguem a mídia juntos.",
        "Without a separate call track, game and call follow media together."), color = Rek.Sub, fontSize = 12.sp)
}

/** Show real program frames during a consented capture; idle is a framing guide. */
@Composable
private fun LiveCanvasPreview(size: Pair<Int,Int>, t: (String,String) -> String, scene: String? = null, active: Boolean = false) {
    var previewEnabled by remember { mutableStateOf(true) }
    val visible = active && previewEnabled
    val frame by StudioProgramPreview.state.collectAsState()
    DisposableEffect(visible) {
        if(visible) StudioProgramPreview.subscribe()
        onDispose { if(visible) StudioProgramPreview.unsubscribe() }
    }
    val image = frame.takeIf { visible }
    val ratio = size.first.toFloat() / size.second.coerceAtLeast(1)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.widthIn(max = minOf(520.dp,260.dp*ratio)).fillMaxWidth().aspectRatio(ratio)
            .clip(RoundedCornerShape(14.dp)).background(Rek.Black)
            .border(1.dp, Rek.Line, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
            if(image != null) Image(image.asImageBitmap(),contentDescription=t("Saída ao vivo","Live program output"),modifier=Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
            else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(if (scene == null) t("Captura de tela","Screen capture") else LiveSceneKind.from(scene).label(t("pt","en") == "pt"),
                    fontWeight = FontWeight.Bold, color = Rek.Text, fontSize = 15.sp, textAlign = TextAlign.Center)
                Text(size.first.toString() + " × " + size.second,
                    color = Rek.Sub, fontSize = 12.sp, textAlign = TextAlign.Center)
            }
        }
        Text(if(image != null) t("Saída ao vivo · pode aparecer na própria captura","Live program · may appear in the capture") else if(visible) t("Aguardando imagem da captura…","Waiting for capture frames…") else if(active) t("Prévia pausada","Preview paused") else t("Inicie a captura para ver a imagem ao vivo","Start capture to see live video"), color = Rek.Sub, fontSize = 11.sp)
        if(active) TextButton(onClick={previewEnabled=!previewEnabled}) {Text(if(previewEnabled)t("Ocultar prévia","Hide preview") else t("Mostrar prévia","Show preview"))}
    }
}

@Composable
private fun LiveWorkspaceMenu(t: (String,String) -> String, live: Boolean, importing: Boolean, onPage: (String) -> Unit, offline: Boolean = false) {
    val items = if (live) listOf("capture" to t("Enquadramento","Screen framing"),"scenes" to t("Editar cenas","Edit scenes"), "audio" to t("Mixer","Mixer"),
        "chat" to "Chat", "companion" to "Companion", "files" to t("Arquivos","Files"))
        else listOf("capture" to t("Enquadramento","Screen framing"),"scenes" to t("Editar cenas","Edit scenes"), "audio" to t("Áudio","Audio"),
            "format" to t("Formato","Format"), "destination" to t("Destino","Destination"), "chat" to "Chat", "companion" to "Companion", "files" to t("Arquivos","Files"))
    val available=items.filterNot { offline && it.first in setOf("destination","companion","chat") }.let { list ->
        if(offline) list.sortedBy { when(it.first){"capture"->0;"audio"->1;"scenes"->2;else->3} } else list
    }
    fun description(id:String)=when(id) {
        "scenes"->t("Organizar fontes e camadas","Arrange sources and layers")
        "capture"->t("Ajustar, preencher, esticar e girar","Fit, fill, stretch and rotate")
        "audio"->t("Microfone, volumes e calls","Microphone, volume and calls")
        "format"->t("Deitado, em pé e qualidade","Landscape, portrait and quality")
        "destination"->t("Conta ou chave RTMP","Account or RTMP key")
        "chat"->t("Mensagens na transmissão","Broadcast messages")
        "companion"->t("Câmera e controle remoto","Remote camera and controls")
        else->t("MP4 e faixas de áudio","MP4 and audio tracks")
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
      val columns=if(maxWidth<420.dp)1 else 2
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (pair in available.chunked(columns)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((id, label) in pair) {
                    Row(Modifier.weight(1f).heightIn(min = 52.dp).clip(RoundedCornerShape(14.dp)).background(Rek.CardHigh)
                        .border(1.dp, Rek.Line, RoundedCornerShape(14.dp)).clickable(enabled = !importing) { onPage(id) }.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                            Text(label, color = Rek.Text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text(description(id),color=Rek.Sub,fontSize=11.sp)
                        }
                        Text("›", color = Rek.Accent, fontSize = 20.sp)
                    }
                }
                if (pair.size < columns) Spacer(Modifier.weight(1f))
            }
        }
      }
    }
}
