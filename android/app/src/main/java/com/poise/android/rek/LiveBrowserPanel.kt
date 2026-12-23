package com.poise.android.rek

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun LiveBrowserSetup(enabled: Boolean, url: String, layout: LiveLayerPlacement,
    editable: Boolean, onEnabled: (Boolean) -> Unit, onUrl: (String) -> Unit,
    onLayout: (LiveLayerPlacement) -> Unit, t: (String, String) -> String) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Rek.CardHigh)
        .border(1.dp, Rek.Line, RoundedCornerShape(18.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Browser Source", color = Rek.Text, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Toggle(t("Widget de navegador", "Browser widget"),
            t("Alertas, metas e chat por URL HTTPS.", "Alerts, goals and chat via HTTPS URL."),
            enabled, editable, onEnabled)
        if (enabled) {
            OutlinedTextField(value = url, onValueChange = { onUrl(it.take(4096)) },
                label = { Text(t("URL privada do widget", "Private widget URL")) },
                placeholder = { Text("https://…") }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                enabled = editable, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            val config = remember(url) { LiveBrowserConfig.parse(url) }
            if (config != null) Text(t("Destino: ", "Origin: ") + config.host, color = Rek.Sub, fontSize = 12.sp)
            else if (url.isNotBlank()) Text(t("Use uma URL HTTPS válida.", "Use a valid HTTPS URL."),
                color = Rek.Amber, fontSize = 12.sp)
            LiveBrowserPlacementControls(layout, editable, true, onLayout, t)
            Text(t("Beta visual: uma fonte por sessão, em todas as cenas, 640 × 360 até 5 FPS. Chroma key remove verde; sem canal de áudio próprio. A URL não é salva pelo REK.",
                "Visual beta: one source per session, across all scenes, 640 × 360 up to 5 FPS. Chroma key removes green; no dedicated audio channel. REK does not save the URL."),
                color = Rek.Sub, fontSize = 12.sp)
        }
    }
}

@Composable
internal fun LiveBrowserRuntimePanel(state: LiveStatus, t: (String, String) -> String) {
    if (state.browserStatus == "off") return
    val context = LocalContext.current
    fun command(name: String) {
        context.startService(Intent(context, RekLiveService::class.java).setAction(RekLiveService.BROWSER).putExtra("command", name))
    }
    var layout by remember(state.browserPlacement) { mutableStateOf(state.browserPlacement) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Rek.CardHigh)
        .border(1.dp, Rek.Line, RoundedCornerShape(18.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Browser Source", color = Rek.Text, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Text(when (state.browserStatus) {
            "active" -> t("Composição ativa", "Compositing active")
            "loading", "waiting" -> t("Carregando widget…", "Loading widget…")
            "hidden" -> t("Oculto · navegador encerrado", "Hidden · browser stopped")
            "invalid" -> t("URL inválida", "Invalid URL")
            else -> t("Falha no widget. A live continua.", "Widget failed. Broadcast continues.")
        }, color = if (state.browserStatus == "active") Rek.Green else if (state.browserStatus in listOf("error", "invalid")) Rek.Amber else Rek.Sub, fontSize = 13.sp)
        if (state.browserStatus != "invalid") {
            ActionButton(if (state.browserStatus in listOf("hidden", "error"))
                t("Mostrar / recarregar", "Show / reload") else t("Ocultar widget", "Hide widget"), Modifier.fillMaxWidth()) {
                command(if (state.browserStatus in listOf("hidden", "error")) "show" else "hide")
            }
            LiveBrowserPlacementControls(layout, true, false, { layout = it }, t)
            ActionButton(t("Aplicar posição e tamanho", "Apply placement"), Modifier.fillMaxWidth(),
                enabled = layout != state.browserPlacement) {
                context.startService(Intent(context, RekLiveService::class.java).setAction(RekLiveService.BROWSER)
                    .putExtra("command", "apply").putExtra("x", layout.x).putExtra("y", layout.y)
                    .putExtra("size", layout.size).putExtra("opacity", layout.opacity))
            }
        }
    }
}

@Composable
private fun LiveBrowserPlacementControls(layout: LiveLayerPlacement, enabled: Boolean, allowKey: Boolean,
    onLayout: (LiveLayerPlacement) -> Unit, t: (String, String) -> String) {
    Level(t("Posição horizontal", "Horizontal position"), layout.x.toInt().toString() + "%", layout.x, 0f..100f,
        enabled = enabled) { onLayout(layout.copy(x = it)) }
    Level(t("Posição vertical", "Vertical position"), layout.y.toInt().toString() + "%", layout.y, 0f..100f,
        enabled = enabled) { onLayout(layout.copy(y = it)) }
    Level(t("Tamanho", "Size"), layout.size.toInt().toString() + "%", layout.size, 10f..100f,
        enabled = enabled) { onLayout(layout.copy(size = it)) }
    Level(t("Opacidade", "Opacity"), layout.opacity.toInt().toString() + "%", layout.opacity, 0f..100f,
        enabled = enabled) { onLayout(layout.copy(opacity = it)) }
    if (allowKey) Toggle(t("Chroma key verde", "Green chroma key"),
        t("Use um fundo verde no widget para recortá-lo.", "Use a green widget background for keying."),
        layout.keyGreen, enabled) { onLayout(layout.copy(keyGreen = it)) }
}
