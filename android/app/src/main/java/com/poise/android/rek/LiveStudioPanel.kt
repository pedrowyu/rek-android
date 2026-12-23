package com.poise.android.rek

import androidx.compose.foundation.background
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

internal data class LiveRequest(val endpoint: String, val key: String, val audio: String,
    val resolution: Int, val bitrate: Int, val localCopy: Boolean)

@Composable
internal fun LiveStudioPanel(recording: Boolean, pending: Boolean, t: (String, String) -> String,
    onStart: (LiveRequest) -> Unit, onStop: () -> Unit) {
    val state by RekLiveService.state.collectAsState()
    var endpoint by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var audio by remember { mutableStateOf("mic") }
    var resolution by remember { mutableIntStateOf(720) }
    var bitrate by remember { mutableIntStateOf(4) }
    var localCopy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val dest = remember(endpoint, key) { LiveDestination.parse(endpoint, key) }
    val busy = state.busy || pending
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Rek.Card)
        .border(1.dp, if (state.phase == "live") Rek.Primary else Rek.Line, RoundedCornerShape(20.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Live Studio", color = Rek.Text, fontWeight = FontWeight.Bold, fontSize = 22.sp, modifier = Modifier.weight(1f))
            if (state.phase == "live") StatusPill("LIVE", Rek.Red) else Badge("BETA", Rek.Accent)
        }
        if (state.busy) {
            Text(state.host.orEmpty(), color = Rek.Sub, fontSize = 13.sp)
            Text(when (state.phase) {
                "live" -> t("Transmissão conectada", "Broadcast connected")
                "stopping" -> t("Encerrando…", "Stopping…")
                else -> t("Conectando…", "Connecting…")
            }, fontSize = 16.sp, color = Rek.Text)
            if (state.phase == "live") {
                Text((state.bitrate / 1000).toString() + " kbps", color = Rek.Accent, fontSize = 14.sp)
                if (state.localCopy) Badge(t("Gravando cópia local", "Recording local copy"), Rek.Green)
            }
            ActionButton(t("Encerrar transmissão", "End broadcast"), Modifier.fillMaxWidth(), primary = true,
                enabled = state.phase != "stopping", onClick = onStop)
        } else {
            if (recording) Text(t("Encerre a gravação atual antes de transmitir.", "Stop the current recording before streaming."), color = Rek.Amber, fontSize = 13.sp)
            Text(t("Use a URL e a chave de transmissão fornecidas pela plataforma. RTMPS é recomendado.",
                "Use the ingest URL and stream key from your platform. RTMPS is recommended."), color = Rek.Sub, fontSize = 13.sp)
            OutlinedTextField(value = endpoint, onValueChange = { endpoint = it.take(300) }, label = { Text(t("URL do servidor", "Server URL")) },
                placeholder = { Text("rtmps://…/live") }, singleLine = true, enabled = !busy && !recording, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            OutlinedTextField(value = key, onValueChange = { key = it.take(512) }, label = { Text(t("Chave da live", "Stream key")) },
                singleLine = true, visualTransformation = PasswordVisualTransformation(), enabled = !busy && !recording, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            if (dest != null && !dest.secure) Text(t("RTMP sem criptografia: sua chave e mídia passam pela rede sem TLS.",
                "Unencrypted RTMP: your key and media travel without TLS."), color = Rek.Amber, fontSize = 12.sp)
            SectionTitle(t("Qualidade", "Quality"))
            Segmented(listOf(480 to "480p", 720 to "720p", 1080 to "1080p"), resolution, !busy && !recording) { resolution = it }
            Level(t("Bitrate", "Bitrate"), bitrate.toString() + " Mbps", bitrate.toFloat(), 2f..8f,
                enabled = !busy && !recording, steps = 5) { bitrate = it.toInt() }
            Text("H.264 · AAC · 30 FPS", color = Rek.Sub, fontSize = 12.sp)
            SectionTitle(t("Fonte de áudio", "Audio source"))
            Segmented(listOf("mic" to t("Microfone", "Microphone"), "device" to t("Interno", "Internal")), audio, !busy && !recording) { audio = it }
            Toggle(t("Salvar cópia local", "Save local copy"), t("MP4 da transmissão no REK.", "Stream MP4 in REK."), localCopy, !busy && !recording) { localCopy = it }
            Text(t("Beta: uma fonte de áudio por vez; sem mixer multifaixa, câmera ou cenas nesta etapa.",
                "Beta: one audio source at a time; no multitrack mixer, camera or scenes in this stage."), color = Rek.Sub, fontSize = 12.sp)
            state.message?.let { code ->
                Text(when (code) {
                    "saved" -> t("Cópia salva na galeria do REK.", "Copy saved in REK gallery.")
                    "auth" -> t("O servidor recusou a autorização.", "Server authorization failed.")
                    "connection", "disconnected", "timeout" -> t("Conexão encerrada ou indisponível.", "Connection ended or unavailable.")
                    "projection" -> t("Captura encerrada pelo Android.", "Capture stopped by Android.")
                    else -> t("Não foi possível iniciar. Revise a qualidade, permissões e destino.", "Unable to start. Check quality, permissions and destination.")
                }, color = if (code == "saved") Rek.Green else Rek.Amber, fontSize = 13.sp)
            }
            ActionButton(if (pending) t("Aguardando permissão…", "Waiting for permission…") else t("Iniciar transmissão", "Start broadcast"),
                Modifier.fillMaxWidth(), primary = true, enabled = dest != null && !busy && !recording) { confirm = true }
        }
    }
    if (confirm && dest != null && !busy) {
        AlertDialog(onDismissRequest = { confirm = false }, title = { Text(t("Iniciar transmissão?", "Start broadcast?")) },
            text = { Text(t("Sua tela e a fonte de áudio escolhida serão enviadas a ", "Your screen and selected audio will be sent to ") + dest.host +
                t(". Avise outras pessoas e não exiba dados privados.", ". Tell other people and avoid showing private information.") +
                if (dest.secure) "" else t(" A conexão não é criptografada.", " The connection is unencrypted.")) },
            confirmButton = { TextButton(onClick = {
                confirm = false
                val request = LiveRequest(endpoint, key, audio, resolution, bitrate, localCopy)
                key = ""
                onStart(request)
            }) { Text(t("Continuar", "Continue")) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(t("Cancelar", "Cancel")) } })
    }
}
