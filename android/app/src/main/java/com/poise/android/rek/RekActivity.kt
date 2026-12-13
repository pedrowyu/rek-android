package com.poise.android.rek

import android.Manifest
import android.app.Activity
import android.media.projection.MediaProjectionManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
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
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale

class RekActivity : ComponentActivity() {
    private var screen by mutableStateOf(true)
    private val projectionPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) launchCapture(result.data)
        else permissionError = t("Captura de tela cancelada.", "Screen capture cancelled.")
    }
    private var gain by mutableStateOf(12f)
    private var agc by mutableStateOf(true)
    private var model by mutableStateOf("DF3")
    private var unprocessed by mutableStateOf(false)
    private var permissionError by mutableStateOf("")
    private val pt get() = Locale.getDefault().language == "pt"
    private fun t(a: String, b: String) = if (pt) a else b
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) begin() else permissionError = t("Permissão de microfone negada.", "Microphone permission denied.")
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) requestMic() else permissionError = t("Permita notificações para gravar.", "Allow notifications to record.")
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val s by MicService.state.collectAsState()
            val cyan = Color(0xFF00E7EE)
            MaterialTheme(colorScheme = darkColorScheme(primary = cyan, background = Color.Black, surface = Color(0xFF15171D))) {
                Column(Modifier.fillMaxSize().background(Color.Black).verticalScroll(rememberScrollState()).padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("REK", style = MaterialTheme.typography.headlineLarge, color = cyan)
                    Text(t("Tela + áudio · Alpha 02", "Screen + audio · Alpha 02"))
                    Text(t("Avise os participantes antes de gravar. O Android pode bloquear o microfone durante chamadas.", "Inform participants before recording. Android may mute the microphone during calls."))
                    Row { Checkbox(screen, { screen = it }, enabled = !s.active); Text(t("Gravar tela (30 FPS)", "Record screen (30 FPS)"), Modifier.padding(top = 12.dp)) }
                    Text(t("Ganho máximo: ", "Maximum gain: ") + "+${gain.toInt()} dB")
                    Slider(value = gain, onValueChange = { gain = it }, valueRange = 0f..30f, enabled = !s.active)
                    Row { Checkbox(agc, { agc = it }, enabled = !s.active); Text(t("Ganho automático", "Automatic gain"), Modifier.padding(top = 12.dp)) }
                    Row { Checkbox(unprocessed, { unprocessed = it }, enabled = !s.active); Text(t("Fonte UNPROCESSED (experimental)", "UNPROCESSED source (experimental)"), Modifier.padding(top = 12.dp)) }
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
                            Text("${s.seconds}s · ${s.message}")
                        }
                    }
                    if (permissionError.isNotEmpty()) Text(permissionError, color = MaterialTheme.colorScheme.error)
                    Button(onClick = { if (s.active) startService(Intent(this@RekActivity, MicService::class.java).setAction(MicService.STOP)) else requestPermissionsForTest() },
                        modifier = Modifier.fillMaxWidth()) { Text(if (s.active) t("Parar gravação", "Stop recording") else t("Iniciar gravação", "Start recording")) }
                    if (!s.active) {
                        s.video?.let { OutlinedButton(onClick = { share(it) }) { Text(t("Compartilhar vídeo MP4", "Share MP4 video")) } }
                        s.internal?.let { OutlinedButton(onClick = { share(it) }) { Text(t("Compartilhar áudio interno WAV", "Share internal audio WAV")) } }
                        s.raw?.let { OutlinedButton(onClick = { share(it) }) { Text(t("Compartilhar original WAV", "Share original WAV")) } }
                        s.treated?.let { OutlinedButton(onClick = { share(it) }) { Text(t("Compartilhar tratado WAV", "Share processed WAV")) } }
                        if (s.raw != null || s.treated != null || s.video != null || s.internal != null) TextButton(onClick = {
                            s.raw?.delete(); s.treated?.delete(); s.video?.delete(); s.internal?.delete(); MicService.state.value = ProbeState()
                        }) { Text(t("Excluir arquivos do teste", "Delete test files")) }
                    }
                    Text(t("A captura interna depende das permissões dos apps. Voz remota em chamadas não é garantida. Mantenha a orientação durante a gravação.", "Internal capture depends on app policies. Remote call audio is not guaranteed. Keep orientation fixed during recording."))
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
        try {
            ContextCompat.startForegroundService(this, Intent(this, MicService::class.java).setAction(MicService.START)
                .putExtra("projection", data).putExtra("gain", gain).putExtra("agc", agc).putExtra("model", model).putExtra("unprocessed", unprocessed))
        } catch (e: Exception) { permissionError = e.javaClass.simpleName }
    }
    private fun share(file: File) {
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(this, "${packageName}.files", file)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(if (file.extension == "mp4") "video/mp4" else "audio/wav")
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "REK"))
    }
}
