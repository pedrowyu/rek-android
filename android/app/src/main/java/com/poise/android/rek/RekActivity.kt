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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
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
    private var accessibilityEnabled by mutableStateOf(false)
    private var accessibilityConsent by mutableStateOf(false)
    private var screen by mutableStateOf(true)
    private var micEnabled by mutableStateOf(true)
    private var floating by mutableStateOf(false)
    private var codec by mutableStateOf("H264")
    private var playbackEnabled by mutableStateOf(true)
    private var resolution by mutableStateOf(1080)
    private var fps by mutableStateOf(30)
    private var bitrate by mutableStateOf(8)
    private var voiceMix by mutableStateOf(1f)
    private var gameMix by mutableStateOf(0.65f)
    private var masterMix by mutableStateOf(1f)
    private var duck by mutableStateOf(6f)
    private var autoBalance by mutableStateOf(true)
    private var source by mutableStateOf("MIC")
    private var gain by mutableStateOf(12f)
    private var agc by mutableStateOf(true)
    private var model by mutableStateOf("Off")
    private var autoGallery by mutableStateOf(true)
    private var useShizuku by mutableStateOf(false)
    private var permissionError by mutableStateOf("")
    private var gallerySaving by mutableStateOf(false)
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

    override fun onResume() { super.onResume(); accessibilityEnabled = RekControlAccessibilityService.isEnabled(this); ShizukuBridge.refresh() }
    override fun onPause() { super.onPause(); saveSettings() }
    private val prefs get() = getSharedPreferences("rek_settings", MODE_PRIVATE)
    private fun loadSettings() {
        val p = prefs
        screen = p.getBoolean("screen", true); micEnabled = p.getBoolean("mic", true); floating = p.getBoolean("floating", false)
        codec = p.getString("codec", "H264")?.takeIf { it in listOf("H264", "H265") } ?: "H264"
        playbackEnabled = p.getBoolean("playback", true)
        resolution = p.getInt("resolution", 1080).takeIf { it in listOf(480, 720, 1080, 1440) } ?: 1080
        fps = p.getInt("fps", 30).takeIf { it in listOf(24, 30, 60) } ?: 30
        bitrate = p.getInt("bitrate", 8).coerceIn(2, 24)
        voiceMix = p.getFloat("voiceMix", 1f).coerceIn(0f, 1.5f); gameMix = p.getFloat("gameMix", 0.65f).coerceIn(0f, 1.5f)
        masterMix = p.getFloat("masterMix", 1f).coerceIn(0f, 1.5f)
        duck = p.getFloat("duck", 6f).coerceIn(0f, 12f)
        autoBalance = p.getBoolean("autoBalance", true)
        source = p.getString("source", "MIC")?.takeIf { it in MicSources.SAFE } ?: "MIC"
        gain = p.getFloat("gain", 12f).coerceIn(0f, 30f); agc = p.getBoolean("agc", true)
        model = p.getString("model", "Off")?.takeIf { it in listOf("Off", "DF3", "GTCRN") } ?: "Off"
        autoGallery = p.getBoolean("autoGallery", true)
        useShizuku = p.getBoolean("shizuku", false)
    }
    private fun saveSettings() {
        prefs.edit().putBoolean("screen", screen).putBoolean("mic", micEnabled).putBoolean("floating", floating)
            .putString("codec", codec).putBoolean("playback", playbackEnabled).putInt("resolution", resolution).putInt("fps", fps)
            .putInt("bitrate", bitrate).putFloat("voiceMix", voiceMix).putFloat("gameMix", gameMix).putFloat("masterMix", masterMix).putFloat("duck", duck).putBoolean("autoBalance", autoBalance)
            .putString("source", source).putFloat("gain", gain).putBoolean("agc", agc).putString("model", model)
            .putBoolean("autoGallery", autoGallery).putBoolean("shizuku", useShizuku).apply()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadSettings()
        ShizukuBridge.init()
        window.statusBarColor = android.graphics.Color.BLACK
        window.navigationBarColor = android.graphics.Color.BLACK
        setContent {
            val s by MicService.state.collectAsState()
            MaterialTheme(colorScheme = darkColorScheme(primary = Rek.Sky, onPrimary = Color.Black, background = Rek.Black,
                onBackground = Rek.Text, surface = Rek.Card, onSurface = Rek.Text, surfaceVariant = Rek.CardHigh,
                onSurfaceVariant = Rek.Sub, error = Rek.Red, outline = Rek.Line)) {
                Surface(Modifier.fillMaxSize(), color = Rek.Black, contentColor = Rek.Text) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Header()
                        Hero(s)
                        if (s.active || s.finalizing) LiveCard(s)
                        Result(s)
                        ShizukuDrawer(s)
                        CallDrawer(s)
                        VideoDrawer(s)
                        MixDrawer(s)
                        VoiceDrawer(s)
                        SaveDrawer(s)
                        DiagnosticDrawer(s)
                        Text(t("A captura interna depende das permissões dos apps. Avise os participantes antes de gravar uma chamada.",
                            "Internal capture depends on app policies. Tell participants before recording a call."),
                            color = Rek.Sub, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                    }
                    if (accessibilityConsent) ConsentDialog()
                }
            }
        }
    }

    @Composable private fun Header() {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Image(painterResource(R.drawable.rek_icon), contentDescription = "REK", modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)))
            Column(Modifier.weight(1f)) {
                Text("REK", fontFamily = Rek.Display, fontWeight = FontWeight.Bold, fontSize = 30.sp, color = Rek.Text, lineHeight = 30.sp)
                Text("Record. Relive. Repeat.", color = Rek.Sub, fontSize = 12.sp)
            }
            Badge("BETA 17", Rek.Sky)
        }
    }

    @Composable private fun Hero(s: ProbeState) {
        val status = when {
            s.finalizing -> t("Salvando vídeo…", "Saving video…")
            s.active && s.paused -> t("Pausado", "Paused")
            s.active -> t("Gravando", "Recording")
            else -> t("Pronto para gravar", "Ready to record")
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Rek.Card).border(1.dp, Rek.Line, RoundedCornerShape(24.dp)).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(if (s.active) clock(s.seconds) else status, fontFamily = Rek.Display, fontWeight = FontWeight.Bold,
                fontSize = if (s.active) 40.sp else 24.sp, color = if (s.active && !s.paused) Rek.Text else Rek.Sub)
            if (s.active) Text(status, color = if (s.paused) Rek.Amber else Rek.Red, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            RecordButton(s.active, s.finalizing, s.paused) {
                if (s.active) startService(Intent(this@RekActivity, MicService::class.java).setAction(MicService.STOP)) else requestPermissionsForTest()
            }
            if (s.active && !s.finalizing) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (s.screenReady) ActionButton(if (s.paused) t("Continuar", "Resume") else t("Pausar", "Pause"), Modifier.weight(1f)) {
                        startService(Intent(this@RekActivity, MicService::class.java).setAction(MicService.PAUSE)) }
                    if (s.hasMic) ActionButton(if (s.micMuted) t("Ativar voz", "Unmute voice") else t("Mutar voz", "Mute voice"), Modifier.weight(1f)) {
                        startService(Intent(this@RekActivity, MicService::class.java).setAction(MicService.MUTE)) }
                }
            } else if (!s.active) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill(t("Tela", "Screen"), screen, modifier = Modifier.weight(1f)) { screen = !screen; if (!screen) micEnabled = true }
                    Pill("Mic", micEnabled, screen, Modifier.weight(1f)) { micEnabled = !micEnabled }
                    Pill(t("Jogo", "Game"), playbackEnabled && screen, screen, Modifier.weight(1f)) { playbackEnabled = !playbackEnabled }
                    Pill(t("Painel", "Panel"), floating, modifier = Modifier.weight(1f)) { toggleFloating(!floating) }
                }
                Text("${resolution}p · $fps FPS · " + (if (useShizuku) "Shizuku · " else "") + if (autoGallery) t("salva na galeria", "saves to gallery") else t("só no app", "app only"),
                    color = Rek.Sub, fontSize = 12.sp)
            }
            if (permissionError.isNotEmpty()) Text(permissionError, color = Rek.Red, fontSize = 13.sp, textAlign = TextAlign.Center)
            // Beta 13 test: Shizuku had stopped (it stops on every reboot) and REK silently recorded without it.
            val shizukuState by ShizukuBridge.status.collectAsState()
            if (useShizuku && shizukuState != ShizukuBridge.Status.READY && !s.finalizing) {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Rek.Amber.copy(alpha = 0.12f)).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(when (shizukuState) {
                        ShizukuBridge.Status.NEEDS_PERMISSION, ShizukuBridge.Status.DENIED -> t("O REK perdeu a permissão do Shizuku. Sem ela, sua voz e a call não entram durante chamadas.", "REK lost Shizuku permission. Without it, your voice and the call are not recorded during calls.")
                        else -> t("Shizuku desligado. Ele para sempre que o celular reinicia. Abra o Shizuku e toque em Iniciar, senão sua voz e a call não entram durante chamadas.", "Shizuku is off. It stops on every reboot. Open Shizuku and tap Start, or your voice and the call won't be recorded during calls.")
                    }, color = Rek.Amber, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ActionButton(t("Abrir Shizuku", "Open Shizuku"), Modifier.weight(1f)) { openShizuku() }
                        ActionButton(t("Verificar", "Check"), Modifier.weight(1f)) {
                            if (ShizukuBridge.refresh() == ShizukuBridge.Status.NEEDS_PERMISSION) ShizukuBridge.requestPermission() }
                    }
                }
            }
        }
    }

    @Composable private fun LiveCard(s: ProbeState) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Rek.Card).border(1.dp, Rek.Line, RoundedCornerShape(20.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionTitle(t("Ao vivo", "Live"))
            if (s.hasMic) Meter(t("Sua voz", "Your voice"), if (s.micMuted) null else s.outputDb, Rek.Cyan,
                when { s.micMuted -> t("mutada", "muted"); s.callBlocked -> t("pausada p/ proteger a call", "paused to protect call")
                       s.silenced == true -> t("silenciada pelo Android", "silenced by Android"); else -> null })
            if (s.hasPlayback) Meter(if (s.shizuku?.contains("call") == true) t("Jogo + call", "Game + call") else t("Áudio do jogo", "Game audio"), s.playbackDb, Rek.Sky)
            s.shizuku?.let { label ->
                val bad = label.startsWith("failed") || label == "unavailable"
                if (bad) Text("Shizuku: $label", color = Rek.Amber, fontSize = 12.sp) else Badge("Shizuku: $label", Rek.Green) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (s.inCall) Badge(t("Call detectada", "Call detected"), Rek.Cyan)
                if (s.inCall) Badge(if (s.accessibility) "REK Control ✓" else t("REK Control desligado", "REK Control off"), if (s.accessibility) Rek.Green else Rek.Amber)
            }
            Level(t("Sensibilidade do mic", "Mic sensitivity"), "+${gain.toInt()} dB", gain, 0f..30f, hint = t("Ajustável durante a gravação.", "Adjustable while recording.")) {
                gain = it; MicService.liveGain = it }
        }
    }

    @Composable private fun Result(s: ProbeState) {
        if (s.active || (s.video == null && s.raw == null && s.internal == null)) return
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Rek.Card).border(1.dp, Rek.Blue.copy(alpha = 0.55f), RoundedCornerShape(20.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionTitle(t("Última gravação", "Last recording"))
            Text("${clock(s.seconds)} · " + friendlyMessage(s.message), color = Rek.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            s.video?.let { video ->
                when {
                    s.galleryUri != null -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Badge(t("Salvo na galeria ✓", "Saved to gallery ✓"), Rek.Green)
                        Text(t("Filmes › REK", "Movies › REK"), color = Rek.Sub, fontSize = 12.sp)
                    }
                    s.galleryStatus?.startsWith("failed") == true -> Text(t("Falha ao salvar na galeria: ", "Gallery save failed: ") + s.galleryStatus, color = Rek.Red, fontSize = 12.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (s.galleryUri == null) ActionButton(if (gallerySaving) t("Salvando…", "Saving…") else t("Salvar na galeria", "Save to gallery"), Modifier.weight(1f), primary = true, enabled = !gallerySaving) { saveToGallery(video) }
                    else ActionButton(t("Abrir vídeo", "Open video"), Modifier.weight(1f), primary = true) { open(Uri.parse(s.galleryUri)) }
                    ActionButton(t("Compartilhar", "Share"), Modifier.weight(1f)) { share(video) }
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

    @Composable private fun ShizukuDrawer(s: ProbeState) {
        val status by ShizukuBridge.status.collectAsState()
        val ready = status == ShizukuBridge.Status.READY
        val badge = when (status) {
            ShizukuBridge.Status.READY -> (if (useShizuku) t("ligado", "on") else t("pronto", "ready")) to Rek.Green
            ShizukuBridge.Status.NEEDS_PERMISSION -> t("falta permissão", "needs permission") to Rek.Amber
            ShizukuBridge.Status.DENIED -> t("negado", "denied") to Rek.Red
            ShizukuBridge.Status.UNSUPPORTED -> t("atualize", "update") to Rek.Amber
            ShizukuBridge.Status.NOT_RUNNING -> t("desligado", "off") to Rek.Sub
        }
        Drawer("shizuku", t("Modo avançado (Shizuku)", "Advanced mode (Shizuku)"), t("Sua voz e a voz da call, sem root", "Your voice and call audio, no root"), badge = badge) {
            Text(t("O Shizuku empresta ao REK as permissões de depuração (ADB) que você mesmo libera pela Depuração sem fio. Com elas o Android permite gravar seu microfone durante a call e o áudio da call (voz dos amigos), sem cortar o que você ouve. Não é root e não mexe no Knox.",
                "Shizuku lends REK the debugging (ADB) permissions you grant through Wireless debugging. With them Android allows recording your mic during calls and the call audio (friends' voices) without muting what you hear. Not root, Knox untouched."), color = Rek.Text, fontSize = 14.sp)
            when (status) {
                ShizukuBridge.Status.READY -> Toggle(t("Usar Shizuku nas gravações", "Use Shizuku for recordings"),
                    t("Grava jogo + call pelo Shizuku e escolhe a melhor faixa de voz", "Records game + call through Shizuku and picks the best voice track"), useShizuku, !s.active) { useShizuku = it }
                ShizukuBridge.Status.NEEDS_PERMISSION -> ActionButton(t("Permitir o REK no Shizuku", "Allow REK in Shizuku"), Modifier.fillMaxWidth(), primary = true) { ShizukuBridge.requestPermission() }
                ShizukuBridge.Status.DENIED -> Text(t("Permissão negada. Abra o app Shizuku › Apps autorizados e ative o REK.", "Permission denied. Open Shizuku › Authorized apps and enable REK."), color = Rek.Red, fontSize = 13.sp)
                ShizukuBridge.Status.UNSUPPORTED -> Text(t("Atualize o Shizuku para a versão 13 ou mais nova.", "Update Shizuku to version 13 or newer."), color = Rek.Amber, fontSize = 13.sp)
                ShizukuBridge.Status.NOT_RUNNING -> Text(t("Como ligar:\n1. Instale o Shizuku (Play Store).\n2. Ative as Opções do desenvolvedor: Configurações › Sobre o telefone › Informações do software › toque 7x em Número de compilação.\n3. No Shizuku, toque em Parear (Depuração sem fio) e siga as instruções. Precisa estar no Wi-Fi.\n4. Toque em Iniciar no Shizuku e volte ao REK.\nDepois de reiniciar o celular, abra o Shizuku e toque em Iniciar de novo.",
                    "How to start:\n1. Install Shizuku (Play Store).\n2. Enable Developer options: Settings › About phone › Software information › tap Build number 7 times.\n3. In Shizuku, tap Pairing (Wireless debugging) and follow the steps. Wi-Fi required.\n4. Tap Start in Shizuku and come back to REK.\nAfter a reboot, open Shizuku and tap Start again."), color = Rek.Sub, fontSize = 13.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionButton(t("Abrir Shizuku", "Open Shizuku"), Modifier.weight(1f)) { openShizuku() }
                ActionButton(t("Verificar", "Check again"), Modifier.weight(1f)) { ShizukuBridge.refresh() }
            }
            if (ready) Text(t("Com o Shizuku o REK grava a voz de quem está na call. Avise todos antes de gravar.", "With Shizuku REK records the voices of people on the call. Tell everyone before recording."), color = Rek.Amber, fontSize = 12.sp)
        }
    }

    private fun openShizuku() {
        val launch = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
        runCatching { startActivity(launch ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=moe.shizuku.privileged.api"))) }
    }

    @Composable private fun CallDrawer(s: ProbeState) {
        Drawer("call", t("Modo call", "Call mode"), t("Discord, WhatsApp e chat de voz de jogos", "Discord, WhatsApp and in-game voice"),
            badge = if (accessibilityEnabled) "REK Control ✓" to Rek.Green else t("desligado", "off") to Rek.Amber, initiallyOpen = !accessibilityEnabled) {
            Text(t("Sua voz: durante uma chamada, o Android só divide o microfone com serviços de acessibilidade. Ative o REK Control para a sua voz entrar na gravação.",
                "Your voice: during a call Android only shares the microphone with accessibility services. Enable REK Control so your voice is recorded."), color = Rek.Text, fontSize = 14.sp)
            Text(t("Proteção da call: quando o Discord ou o WhatsApp abre o microfone, o REK solta o dele por alguns segundos para a call conectar e só depois volta. Se perceber que está atrapalhando a call, o REK desliga a própria voz até a call terminar.",
                "Call protection: when Discord or WhatsApp opens the microphone, REK releases its own for a few seconds so the call can connect, then comes back. If it detects it is interfering, REK turns its voice track off until the call ends."), color = Rek.Sub, fontSize = 13.sp)
            Text(t("Voz dos amigos: entra apenas se o app tocar o áudio como mídia ou jogo. O áudio de chamada do Discord e do WhatsApp não pode ser capturado por apps comuns.",
                "Friends' voices: included only when the app plays them as media or game audio. Discord and WhatsApp call audio cannot be captured by ordinary apps."), color = Rek.Sub, fontSize = 13.sp)
            ActionButton(if (accessibilityEnabled) t("Gerenciar REK Control", "Manage REK Control") else t("Ativar REK Control", "Enable REK Control"), Modifier.fillMaxWidth(), primary = !accessibilityEnabled, enabled = !s.active) {
                if (accessibilityEnabled) startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) else accessibilityConsent = true }
            if (!accessibilityEnabled) {
                Text(t("Opção bloqueada? Por ter sido instalado fora da Play Store, abra Informações do app › ⋮ › Permitir configurações restritas e volte aqui.",
                    "Option greyed out? Because the app was sideloaded, open App info › ⋮ › Allow restricted settings and come back."), color = Rek.Sub, fontSize = 12.sp)
                ActionButton(t("Abrir informações do app", "Open app info"), Modifier.fillMaxWidth(), enabled = !s.active) {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
            }
        }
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

    @Composable private fun MixDrawer(s: ProbeState) {
        fun pct(v: Float) = "${(v * 100).toInt()}%"
        Drawer("mix", t("Volumes", "Volumes"), (if (autoBalance) t("Auto · ", "Auto · ") else "") + t("Voz ", "Voice ") + pct(voiceMix) + t(" · Jogo/call ", " · Game/call ") + pct(gameMix) + " · " + t("Destaque ", "Priority ") + "${duck.toInt()} dB") {
            Toggle(t("Equilibrar voz e call automaticamente", "Balance voice and call automatically"),
                t("Mede os dois volumes no fim e deixa sua voz um pouco acima da call", "Measures both levels at the end and puts your voice slightly above the call"), autoBalance) { autoBalance = it; MicService.autoBalance = it }
            Level(t("Sua voz", "Your voice"), pct(voiceMix), voiceMix, 0f..1.5f, hint = if (autoBalance) t("Ajuste fino por cima do equilíbrio automático.", "Fine-tune on top of automatic balance.") else null) { voiceMix = it; MicService.voiceLevel = it }
            Level(t("Jogo e call (amigos)", "Game and call (friends)"), pct(gameMix), gameMix, 0f..1.5f, enabled = playbackEnabled) { gameMix = it; MicService.gameLevel = it }
            Level(t("Volume geral da gravação", "Recording master volume"), pct(masterMix), masterMix, 0f..1.5f) { masterMix = it; MicService.masterLevel = it }
            Level(t("Destaque da sua voz", "Voice priority"), if (duck < 0.5f) t("desligado", "off") else "-${duck.toInt()} dB", duck, 0f..12f, steps = 11,
                hint = t("Enquanto você fala, o jogo e a call abaixam esse tanto na gravação, para a sua voz aparecer. Seus amigos não são afetados.",
                    "While you talk, game and call drop by this much in the recording so your voice stands out. Friends are not affected.")) { duck = it; MicService.duckDb = it }
            Text(t("Os volumes podem ser mudados durante a gravação; valem para o vídeo final. Acima de 100% há proteção contra estouro.",
                "Volumes can be changed while recording and apply to the final video. Above 100% clipping protection kicks in."), color = Rek.Sub, fontSize = 12.sp)
        }
    }

    @Composable private fun VoiceDrawer(s: ProbeState) {
        Drawer("voice", t("Microfone e IA", "Microphone & AI"), "+${gain.toInt()} dB · " + (if (agc) "AGC · " else "") + t("IA ", "AI ") + model + " · " + source) {
            Level(t("Sensibilidade do mic", "Mic sensitivity"), "+${gain.toInt()} dB", gain, 0f..30f,
                hint = t("Aumenta só a voz da gravação; seus amigos não são afetados. Com ganho automático, este é o limite máximo.",
                    "Boosts the recorded voice only; friends are not affected. With automatic gain this is the maximum.")) { gain = it; MicService.liveGain = it }
            Toggle(t("Ganho automático", "Automatic gain"), t("Equilibra fala baixa e alta", "Evens out quiet and loud speech"), agc, !s.active) { agc = it }
            SectionTitle(t("Isolamento de ruído (IA)", "Noise isolation (AI)"))
            Segmented(listOf("Off" to t("Desligado", "Off"), "DF3" to "DeepFilter", "GTCRN" to "GTCRN"), model, !s.active) { model = it }
            SectionTitle(t("Fonte do microfone", "Microphone source"))
            Segmented(listOf("MIC" to "MIC", "DEFAULT" to t("Padrão", "Default"), "VOICE_RECOGNITION" to "VR", "UNPROCESSED" to "RAW"), source, !s.active) { source = it }
            Text(t("Esta fonte vale fora de calls. Durante uma call o REK usa VR, depois Padrão e MIC, e lembra qual funcionou no seu celular.",
                "This source applies outside calls. During a call REK uses VR, then Default and MIC, and remembers which one worked on your phone."), color = Rek.Sub, fontSize = 12.sp)
        }
    }

    @Composable private fun SaveDrawer(s: ProbeState) {
        Drawer("save", t("Salvar e controles", "Saving & controls"), (if (autoGallery) t("Galeria automática", "Auto gallery") else t("Só no app", "App only")) + " · " + (if (floating) t("painel ligado", "panel on") else t("painel desligado", "panel off"))) {
            Toggle(t("Salvar na galeria automaticamente", "Save to gallery automatically"), t("Vídeo final com voz + jogo em Filmes › REK", "Final video with voice + game in Movies › REK"), autoGallery, !s.active) { autoGallery = it }
            Toggle(t("Painel flutuante", "Floating panel"), t("Cronômetro, pausar, mutar e parar por cima do jogo", "Timer, pause, mute and stop over your game"), floating, !s.active) { toggleFloating(it) }
        }
    }

    @Composable private fun DiagnosticDrawer(s: ProbeState) {
        Drawer("diag", t("Diagnóstico", "Diagnostics"), t("Rota, modo de áudio e relatório da call", "Route, audio mode and call report")) {
            listOf(t("Microfone", "Microphone") to s.micStatus, t("Fonte ativa", "Active source") to s.micSource,
                t("Rota", "Route") to s.route, t("Modo de áudio", "Audio mode") to s.audioMode,
                t("Silenciado pelo Android", "Silenced by Android") to when (s.silenced) { true -> t("sim", "yes"); false -> t("não", "no"); null -> "—" },
                t("Áudio interno", "Internal audio") to s.playbackStatus,
                t("Reinícios / proteções", "Restarts / guards") to "${s.micRestarts} / ${s.guardYields}",
                t("Lacunas preenchidas", "Gaps filled") to "${s.micPaddedMs} ms").forEach { (k, v) ->
                Row(Modifier.fillMaxWidth()) {
                    Text(k, color = Rek.Sub, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Text(v, color = Rek.Text, fontSize = 13.sp, textAlign = TextAlign.End, modifier = Modifier.weight(1.3f))
                }
            }
            s.report?.let { report -> ActionButton(t("Enviar relatório da call", "Share call report"), Modifier.fillMaxWidth()) {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report), "REK")) } }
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
    private fun requestPermissionsForTest() {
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
        saveSettings()
        try {
            ContextCompat.startForegroundService(this, Intent(this, MicService::class.java).setAction(MicService.START)
                .putExtra("projection", data).putExtra("gain", gain).putExtra("agc", agc).putExtra("model", model).putExtra("source", source)
                .putExtra("micEnabled", micEnabled).putExtra("floating", floating && (RekControlAccessibilityService.instance != null || Settings.canDrawOverlays(this)))
                .putExtra("codec", codec).putExtra("resolution", resolution).putExtra("fps", fps).putExtra("bitrate", bitrate)
                .putExtra("playbackEnabled", playbackEnabled).putExtra("voiceMix", voiceMix).putExtra("gameMix", gameMix)
                .putExtra("masterMix", masterMix).putExtra("duck", duck).putExtra("autoBalance", autoBalance).putExtra("autoGallery", autoGallery)
                .putExtra("shizuku", useShizuku && ShizukuBridge.refresh() == ShizukuBridge.Status.READY)
                .putExtra("shizukuWanted", useShizuku).putExtra("shizukuStatus", ShizukuBridge.status.value.name))
        } catch (e: Exception) { permissionError = e.javaClass.simpleName }
    }
    private fun share(file: File) {
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(this, "${packageName}.files", file)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(if (file.extension == "mp4") "video/mp4" else "audio/wav")
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "REK"))
    }
}
