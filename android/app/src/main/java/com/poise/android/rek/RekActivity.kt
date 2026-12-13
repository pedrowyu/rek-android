package com.poise.android.rek

import android.Manifest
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
                    Text(t("Laboratório de áudio · Alpha 01", "Audio lab · Alpha 01"))
                    Text(t("Avise os participantes antes de gravar. O Android pode bloquear o microfone durante chamadas.", "Inform participants before recording. Android may mute the microphone during calls."))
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
                        modifier = Modifier.fillMaxWidth()) { Text(if (s.active) t("Parar teste", "Stop test") else t("Iniciar teste de microfone", "Start microphone test")) }
                    if (!s.active) {
                        s.raw?.let { OutlinedButton(onClick = { share(it) }) { Text(t("Compartilhar original WAV", "Share original WAV")) } }
                        s.treated?.let { OutlinedButton(onClick = { share(it) }) { Text(t("Compartilhar tratado WAV", "Share processed WAV")) } }
                        if (s.raw != null || s.treated != null) TextButton(onClick = {
                            s.raw?.delete(); s.treated?.delete(); MicService.state.value = ProbeState()
                        }) { Text(t("Excluir arquivos do teste", "Delete test files")) }
                    }
                    Text(t("Somente microfone nesta versão. Tela e áudio remoto ainda não implementados.", "Microphone only in this version. Screen and remote call audio not implemented."))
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
        try {
            ContextCompat.startForegroundService(this, Intent(this, MicService::class.java).setAction(MicService.START)
                .putExtra("gain", gain).putExtra("agc", agc).putExtra("model", model).putExtra("unprocessed", unprocessed))
        } catch (e: Exception) { permissionError = e.javaClass.simpleName }
    }
    private fun share(file: File) {
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(this, "${packageName}.files", file)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("audio/wav")
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "REK"))
    }
}
