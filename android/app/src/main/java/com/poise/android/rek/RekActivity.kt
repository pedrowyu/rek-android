package com.poise.android.rek

import android.Manifest
import android.app.Activity
import android.media.projection.MediaProjectionManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityManager
import android.content.ComponentName
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.Alignment
import com.poise.android.R
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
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
    private var source by mutableStateOf("MIC")
    private val projectionPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) launchCapture(result.data)
        else permissionError = t("Captura de tela cancelada.", "Screen capture cancelled.")
    }
    private var gain by mutableStateOf(12f)
    private var agc by mutableStateOf(true)
    private var model by mutableStateOf("Off")
    private var permissionError by mutableStateOf("")
    private val pt get() = Locale.getDefault().language == "pt"
    private fun t(a: String, b: String) = if (pt) a else b
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) begin() else permissionError = t("Permissão de microfone negada.", "Microphone permission denied.")
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) requestMic() else permissionError = t("Permita notificações para gravar.", "Allow notifications to record.")
    }
    override fun onResume() {
        super.onResume()
        accessibilityEnabled = RekControlAccessibilityService.isEnabled(this)
    }
    override fun onPause() { super.onPause(); saveSettings() }
    private val prefs get() = getSharedPreferences("rek_settings", MODE_PRIVATE)
    /** Settings persist between launches (Beta 05). Invalid stored values fall back to defaults. */
    private fun loadSettings() {
        val p = prefs
        screen = p.getBoolean("screen", true); micEnabled = p.getBoolean("mic", true); floating = p.getBoolean("floating", false)
        codec = p.getString("codec", "H264")?.takeIf { it in listOf("H264", "H265") } ?: "H264"
        playbackEnabled = p.getBoolean("playback", true)
        resolution = p.getInt("resolution", 1080).takeIf { it in listOf(480, 720, 1080, 1440) } ?: 1080
        fps = p.getInt("fps", 30).takeIf { it in listOf(24, 30, 60) } ?: 30
        bitrate = p.getInt("bitrate", 8).coerceIn(2, 24)
        voiceMix = p.getFloat("voiceMix", 1f).coerceIn(0f, 1f); gameMix = p.getFloat("gameMix", 0.65f).coerceIn(0f, 1f)
        source = p.getString("source", "MIC")?.takeIf { it in MicSources.SAFE } ?: "MIC"
        gain = p.getFloat("gain", 12f).coerceIn(0f, 30f); agc = p.getBoolean("agc", true)
        model = p.getString("model", "Off")?.takeIf { it in listOf("Off", "DF3", "GTCRN") } ?: "Off"
    }
    private fun saveSettings() {
        prefs.edit().putBoolean("screen", screen).putBoolean("mic", micEnabled).putBoolean("floating", floating)
            .putString("codec", codec).putBoolean("playback", playbackEnabled).putInt("resolution", resolution).putInt("fps", fps)
            .putInt("bitrate", bitrate).putFloat("voiceMix", voiceMix).putFloat("gameMix", gameMix).putString("source", source)
            .putFloat("gain", gain).putBoolean("agc", agc).putString("model", model).apply()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadSettings()
        window.statusBarColor = android.graphics.Color.BLACK
        window.navigationBarColor = android.graphics.Color.BLACK
        setContent {
            val s by MicService.state.collectAsState()
            val cyan = Color(0xFF00E7EE)
            MaterialTheme(colorScheme = darkColorScheme(
                primary = cyan, onPrimary = Color.Black,
                background = Color.Black, onBackground = Color(0xFFF4F6FA),
                surface = Color(0xFF15171D), onSurface = Color(0xFFF4F6FA),
                surfaceVariant = Color(0xFF222632), onSurfaceVariant = Color(0xFFD4D9E3),
                secondaryContainer = Color(0xFF123E85), onSecondaryContainer = Color.White,
                outline = Color(0xFF8993A6)
            )) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
                Column(Modifier.fillMaxSize().background(Color.Black).verticalScroll(rememberScrollState()).padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth().background(Brush.horizontalGradient(listOf(Color(0xFF1018CE), Color(0xFF0055EF), Color(0xFF00A9EF))), RoundedCornerShape(20.dp)).padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Image(painterResource(R.drawable.rek_icon), contentDescription = "REK", modifier = Modifier.size(64.dp))
                        Column { Text("REK", style = MaterialTheme.typography.headlineLarge, color = Color.White)
                            Text("Record. Relive. Repeat.", color = Color.White) }
                    }
                    Text(t("Gravador de tela · Beta 05", "Screen recorder · Beta 05"), style = MaterialTheme.typography.titleLarge)
                    Text(t("Avise os participantes antes de gravar. O Android pode bloquear o microfone durante chamadas.", "Inform participants before recording. Android may mute the microphone during calls."))
                    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFF0B1426), contentColor = Color(0xFFF4F6FA))) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(t("Modo call · Discord, WhatsApp, voz do jogo", "Call mode · Discord, WhatsApp, game voice"), style = MaterialTheme.typography.titleMedium)
                            Text((if (accessibilityEnabled) "● " else "○ ") + t("REK Control (acessibilidade): ", "REK Control (accessibility): ") + if (accessibilityEnabled) t("ativado", "enabled") else t("desativado", "disabled"),
                                color = if (accessibilityEnabled) Color(0xFF00E7EE) else Color(0xFFFFB020))
                            Text(t("Sua voz: durante uma chamada o Android só divide o microfone com serviços de acessibilidade. Sem o REK Control, a sua voz tende a ficar muda na gravação.", "Your voice: during a call Android only shares the microphone with accessibility services. Without REK Control your voice is likely to be silent in the recording."), style = MaterialTheme.typography.bodySmall)
                            Text(t("Voz dos amigos: entra apenas se o app tocar o áudio como mídia ou jogo (comum em chats de voz de jogos). Discord e WhatsApp usam áudio de chamada, que apps comuns não podem capturar.", "Friends' voices: included only when the app plays them as media or game audio (common for in-game voice chat). Discord and WhatsApp use call audio, which ordinary apps cannot capture."), style = MaterialTheme.typography.bodySmall)
                            Text(t("Se o Android silenciar o microfone, o REK tenta outra fonte segura e mantém o vídeo sincronizado. Nada muda no áudio que seus amigos ouvem.", "If Android silences the mic, REK tries another safe source and keeps the video in sync. Nothing changes in what your friends hear."), style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(onClick = { if (accessibilityEnabled) startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) else accessibilityConsent = true }, enabled = !s.active) { Text(if (accessibilityEnabled) t("Gerenciar REK Control", "Manage REK Control") else t("Ativar REK Control", "Enable REK Control")) }
                            if (!accessibilityEnabled) Text(t("APK instalado manualmente: se a opção aparecer bloqueada, abra Informações do app REK › ⋮ › Permitir configurações restritas, e então volte aqui. Faça isso só para apps em que você confia.", "Sideloaded APK: if the option is greyed out, open REK App info › ⋮ › Allow restricted settings, then come back. Only do this for apps you trust."), style = MaterialTheme.typography.bodySmall, color = Color(0xFFD4D9E3))
                            if (!accessibilityEnabled) TextButton(onClick = { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }, enabled = !s.active) { Text(t("Abrir informações do app", "Open app info")) }
                        }
                    }
                    Row { Checkbox(screen, { screen = it; if (!it) micEnabled = true }, enabled = !s.active); Text(t("Gravar tela", "Record screen"), Modifier.padding(top = 12.dp)) }
                    Row { Checkbox(micEnabled, { micEnabled = it }, enabled = !s.active && screen); Text(t("Capturar microfone", "Capture microphone"), Modifier.padding(top = 12.dp)) }
                    Row { Checkbox(floating, { enabled -> floating = enabled; if (enabled && !accessibilityEnabled && !Settings.canDrawOverlays(this@RekActivity)) startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }, enabled = !s.active); Text(t("Controles flutuantes", "Floating controls"), Modifier.padding(top = 12.dp)) }
                    if (screen) {
                        Text(t("Resolução", "Resolution"), style = MaterialTheme.typography.titleMedium)
                        Column { listOf(listOf(480, 720), listOf(1080, 1440)).forEach { group -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { group.forEach { n -> FilterChip(resolution == n, { resolution = n }, { Text("${n}p") }, enabled = !s.active) } } } }
                        Text(t("1440p pode ampliar a imagem sem ganhar detalhes. Depende do encoder.", "1440p may upscale without adding detail. Encoder support required."), style = MaterialTheme.typography.bodySmall)
                        Text(t("Quadros por segundo", "Frames per second"))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(24, 30, 60).forEach { n -> FilterChip(fps == n, { fps = n }, { Text("$n FPS") }, enabled = !s.active) } }
                        Text(t("Codec de vídeo", "Video codec"))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("H264", "H265").forEach { c -> FilterChip(codec == c, { codec = c }, { Text(c) }, enabled = !s.active) } }
                        Text(t("Bitrate: ", "Bitrate: ") + "$bitrate Mbps")
                        Slider(bitrate.toFloat(), { bitrate = it.toInt() }, enabled = !s.active, valueRange = 2f..24f, steps = 21)
                        Row { Checkbox(playbackEnabled, { playbackEnabled = it }, enabled = !s.active); Text(t("Áudio interno permitido", "Allowed internal audio"), Modifier.padding(top = 12.dp)) }
                        Text(t("Mixer · voz: ", "Mixer · voice: ") + "${(voiceMix * 100).toInt()}%")
                        Slider(voiceMix, { voiceMix = it }, enabled = !s.active)
                        if (playbackEnabled) { Text(t("Mixer · jogo/mídia: ", "Mixer · game/media: ") + "${(gameMix * 100).toInt()}%"); Slider(gameMix, { gameMix = it }, enabled = !s.active) }
                    }
                    Divider()
                    Text(t("REK Voice", "REK Voice"), style = MaterialTheme.typography.titleLarge)
                    Text(t("Ganho máximo: ", "Maximum gain: ") + "+${gain.toInt()} dB")
                    Slider(value = gain, onValueChange = { gain = it }, valueRange = 0f..30f, enabled = !s.active)
                    Row { Checkbox(agc, { agc = it }, enabled = !s.active); Text(t("Ganho automático", "Automatic gain"), Modifier.padding(top = 12.dp)) }
                    Text(t("Fonte de microfone", "Microphone source"))
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) { listOf("MIC", "UNPROCESSED", "VOICE_RECOGNITION").forEach { option -> FilterChip(source == option, { source = option }, { Text(if (option == "VOICE_RECOGNITION") "VR" else option) }, enabled = !s.active) } }
                    Text(t("VR = reconhecimento de voz; não é a voz remota da chamada. Em chamadas, o REK alterna entre MIC, VR e UNPROCESSED se o Android silenciar a fonte escolhida.", "VR = voice recognition; not remote call audio. During calls REK rotates MIC, VR and UNPROCESSED if Android silences the chosen source."), style = MaterialTheme.typography.bodySmall)
                    Text(t("Modelo de isolamento", "Isolation model"))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Off", "DF3", "GTCRN").forEach { option ->
                            FilterChip(selected = model == option, onClick = { model = option }, enabled = !s.active,
                                label = { Text(option) })
                        }
                    }
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Text(t("Entrada", "Input") + ": %.1f dBFS".format(s.inputDb))
                            LinearProgressIndicator(progress = ((s.inputDb + 60f) / 60f).coerceIn(0f, 1f), modifier = Modifier.fillMaxWidth())
                            Text(t("Tratado", "Processed") + ": %.1f dBFS".format(s.outputDb))
                            LinearProgressIndicator(progress = ((s.outputDb + 60f) / 60f).coerceIn(0f, 1f), modifier = Modifier.fillMaxWidth())
                            Text(t("Rota: ", "Route: ") + s.route)
                            Text(t("Silenciado pelo Android: ", "Silenced by Android: ") + when(s.silenced) { true -> t("Sim", "Yes"); false -> t("Não", "No"); null -> t("Desconhecido", "Unknown") })
                            Text(t("Modo de áudio: ", "Audio mode: ") + s.audioMode)
                            Text(t("Áudio interno: ", "Internal audio: ") + s.playbackStatus)
                            if (s.playbackDb != null) Text("%.1f dBFS".format(s.playbackDb))
                            if (s.silenced == true) Text(t("O sistema silenciou a entrada; ganho não recupera áudio ausente.", "Android muted the input; gain cannot restore missing audio."), color = MaterialTheme.colorScheme.error)
                            Text(t("Microfone: ", "Microphone: ") + s.micStatus)
                            Text(t("Fonte ativa: ", "Active source: ") + s.micSource + " · " + t("reinícios: ", "restarts: ") + s.micRestarts + (if (s.micPaddedMs > 0) " · " + t("lacunas preenchidas: ", "gaps filled: ") + "${s.micPaddedMs} ms" else ""))
                            if (s.inCall) Text(t("Chamada detectada pelo Android", "Call detected by Android") + if (s.accessibility) " · REK Control ✓" else t(" · REK Control desativado", " · REK Control off"), color = Color(0xFF00E7EE))
                            if (s.micMuted) Text(t("Voz silenciada apenas na gravação; a call não foi alterada.", "Voice muted in recording only; call unchanged."))
                            Text("${s.seconds}s · ${s.message}")
                        }
                    }
                    if (permissionError.isNotEmpty()) Text(permissionError, color = MaterialTheme.colorScheme.error)
                    Button(onClick = { if (s.active) startService(Intent(this@RekActivity, MicService::class.java).setAction(MicService.STOP)) else requestPermissionsForTest() },
                        modifier = Modifier.fillMaxWidth(), enabled = !s.finalizing) { Text(if (s.finalizing) t("Salvando", "Saving") else if (s.active) t("Parar gravação", "Stop recording") else t("Iniciar gravação", "Start recording")) }
                    if (s.active && !s.finalizing && s.micStatus != "Off") OutlinedButton(onClick = { startService(Intent(this@RekActivity, MicService::class.java).setAction(MicService.MUTE)) }, modifier = Modifier.fillMaxWidth()) { Text(if (s.micMuted) t("Reativar voz na gravação", "Unmute recording mic") else t("Silenciar voz na gravação", "Mute recording mic")) }
                    if (s.active && s.screenReady && !s.finalizing) OutlinedButton(onClick = { startService(Intent(this@RekActivity, MicService::class.java).setAction(MicService.PAUSE)) }, modifier = Modifier.fillMaxWidth()) { Text(if (s.paused) t("Continuar", "Resume") else t("Pausar", "Pause")) }
                    if (!s.active) {
                        s.report?.let { report -> OutlinedButton(onClick = { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report), "REK")) }, modifier = Modifier.fillMaxWidth()) { Text(t("Enviar diagnóstico da call", "Share call diagnostic")) } }
                        s.video?.let { OutlinedButton(onClick = { share(it) }) { Text(t("Compartilhar vídeo MP4", "Share MP4 video")) } }
                        s.internal?.let { OutlinedButton(onClick = { share(it) }) { Text(t("Compartilhar áudio interno WAV", "Share internal audio WAV")) } }
                        s.raw?.let { OutlinedButton(onClick = { share(it) }) { Text(t("Compartilhar original WAV", "Share original WAV")) } }
                        s.treated?.let { OutlinedButton(onClick = { share(it) }) { Text(t("Compartilhar tratado WAV", "Share processed WAV")) } }
                        if (s.raw != null || s.treated != null || s.video != null || s.internal != null) TextButton(onClick = {
                            s.raw?.delete(); s.treated?.delete(); s.video?.delete(); s.internal?.delete(); MicService.state.value = ProbeState()
                        }) { Text(t("Excluir arquivos do teste", "Delete test files")) }
                    }
                    if (accessibilityConsent) AlertDialog(onDismissRequest = { accessibilityConsent = false },
                        title = { Text(t("Atalho de acessibilidade REK", "REK accessibility shortcut")) },
                        text = { Text(t("O REK Control recebe apenas o acionamento do botão de acessibilidade (pausar/continuar) e exibe os controles flutuantes do próprio REK. Não lê janelas, mensagens ou teclas, não executa gestos, não inicia gravações e não coleta nem compartilha dados pela API de acessibilidade. Com ele ativo, o Android aplica ao REK as regras de microfone de serviços de acessibilidade, o que pode permitir gravar a sua própria voz durante chamadas. Isso não libera o áudio dos outros participantes. Avise quem estiver na chamada antes de gravar. Você pode desativá-lo a qualquer momento.", "REK Control only receives accessibility-button presses (pause/resume) and shows REK's own floating controls. It does not read windows, messages or keys, perform gestures, start recordings, or collect/share data through the accessibility API. While enabled, Android applies accessibility-service microphone rules to REK, which may allow recording your own voice during calls. It does not unlock other participants' audio. Tell people on the call before recording. You can disable it at any time.")) },
                        confirmButton = { TextButton(onClick = { accessibilityConsent = false; startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text(t("Concordo · abrir configurações", "Agree · open settings")) } },
                        dismissButton = { TextButton(onClick = { accessibilityConsent = false }) { Text(t("Cancelar", "Cancel")) } })
                    Text(t("A captura interna depende das permissões dos apps. Voz remota em chamadas não é garantida. Mantenha a orientação durante a gravação.", "Internal capture depends on app policies. Remote call audio is not guaranteed. Keep orientation fixed during recording."))
                }
            }
        }
        }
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
                .putExtra("projection", data).putExtra("gain", gain).putExtra("agc", agc).putExtra("model", model).putExtra("source", source).putExtra("micEnabled", micEnabled).putExtra("floating", floating && (RekControlAccessibilityService.instance != null || Settings.canDrawOverlays(this))).putExtra("codec", codec).putExtra("resolution", resolution).putExtra("fps", fps).putExtra("bitrate", bitrate).putExtra("playbackEnabled", playbackEnabled).putExtra("voiceMix", voiceMix).putExtra("gameMix", gameMix))
        } catch (e: Exception) { permissionError = e.javaClass.simpleName }
    }
    private fun share(file: File) {
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(this, "${packageName}.files", file)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(if (file.extension == "mp4") "video/mp4" else "audio/wav")
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "REK"))
    }
}
