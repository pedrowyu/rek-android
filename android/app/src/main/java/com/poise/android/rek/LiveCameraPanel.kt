package com.poise.android.rek

import android.content.Intent
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun LiveCameraSetup(enabled: Boolean, config: LiveCameraConfig, editable: Boolean,
    onEnabled: (Boolean) -> Unit, onConfig: (LiveCameraConfig) -> Unit, t: (String, String) -> String) {
    val supported = Build.VERSION.SDK_INT >= 30
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Rek.CardHigh)
        .border(1.dp, Rek.Line, RoundedCornerShape(18.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Facecam", color = Rek.Text, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Toggle(t("Incluir câmera", "Include camera"),
            t("Vídeo da câmera na composição da live.", "Camera video in the live composition."),
            enabled && supported, editable && supported, onEnabled)
        if (!supported) Text(t("A Facecam beta requer Android 11 ou superior.", "Facecam beta requires Android 11 or later."),
            color = Rek.Amber, fontSize = 12.sp)
        if (enabled && supported) {
            Segmented(listOf(true to t("Frontal", "Front"), false to t("Traseira", "Rear")),
                config.front, editable) { onConfig(config.copy(front = it, mirror = it)) }
            Toggle(t("Espelhar câmera", "Mirror camera"), null, config.mirror, editable) {
                onConfig(config.copy(mirror = it))
            }
            CameraPlacementControls(config.placement, editable, { onConfig(config.copy(placement = it)) }, t)
            Text(t("Beta: até 640 × 480 / 10 FPS, sem microfone adicional. A orientação e a câmera são escolhidas antes da live.",
                "Beta: up to 640 × 480 / 10 FPS, no additional microphone. Choose orientation and lens before the broadcast."),
                color = Rek.Sub, fontSize = 12.sp)
        }
    }
}

@Composable
internal fun LiveCameraRuntimePanel(state: LiveStatus, t: (String, String) -> String) {
    if (state.cameraStatus == "off") return
    val context = LocalContext.current
    var layout by remember(state.cameraPlacement) { mutableStateOf(state.cameraPlacement) }
    fun command(name: String) {
        context.startService(Intent(context, RekLiveService::class.java)
            .setAction(RekLiveService.CAMERA).putExtra("command", name))
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Rek.CardHigh)
        .border(1.dp, Rek.Line, RoundedCornerShape(18.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Facecam", color = Rek.Text, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Text(when (state.cameraStatus) {
            "active" -> t("Câmera na composição", "Camera in composition")
            "loading", "waiting" -> t("Abrindo câmera…", "Opening camera…")
            "hidden" -> t("Oculta · captura encerrada", "Hidden · capture stopped")
            "unavailable" -> t("Câmera indisponível nesta sessão.", "Camera unavailable in this session.")
            else -> t("Falha na câmera. A live continua.", "Camera failed. Broadcast continues.")
        }, color = if (state.cameraStatus == "active") Rek.Green else if (state.cameraStatus in listOf("error","unavailable")) Rek.Amber else Rek.Sub, fontSize = 13.sp)
        if (state.cameraStatus != "unavailable") {
            Text((if (state.cameraFront) t("Frontal", "Front") else t("Traseira", "Rear")) +
                if (state.cameraMirror) t(" · Espelhada", " · Mirrored") else "",
                color = Rek.Sub, fontSize = 12.sp)
            val hidden = state.cameraStatus in listOf("hidden","error")
            ActionButton(if (hidden) t("Mostrar câmera", "Show camera") else t("Desligar câmera", "Turn off camera"),
                Modifier.fillMaxWidth()) { command(if (hidden) "show" else "hide") }
            CameraPlacementControls(layout, true, { layout = it }, t)
            ActionButton(t("Aplicar posição e tamanho", "Apply placement"), Modifier.fillMaxWidth(),
                enabled = layout != state.cameraPlacement) {
                context.startService(Intent(context, RekLiveService::class.java)
                    .setAction(RekLiveService.CAMERA).putExtra("command", "apply")
                    .putExtra("x", layout.x).putExtra("y", layout.y)
                    .putExtra("size", layout.size).putExtra("opacity", layout.opacity))
            }
        }
    }
}

@Composable
private fun CameraPlacementControls(layout: LiveLayerPlacement, enabled: Boolean,
    onLayout: (LiveLayerPlacement) -> Unit, t: (String, String) -> String) {
    Level(t("Posição horizontal", "Horizontal position"), layout.x.toInt().toString() + "%", layout.x, 0f..100f,
        enabled = enabled) { onLayout(layout.copy(x = it)) }
    Level(t("Posição vertical", "Vertical position"), layout.y.toInt().toString() + "%", layout.y, 0f..100f,
        enabled = enabled) { onLayout(layout.copy(y = it)) }
    Level(t("Tamanho", "Size"), layout.size.toInt().toString() + "%", layout.size, 10f..100f,
        enabled = enabled) { onLayout(layout.copy(size = it)) }
    Level(t("Opacidade", "Opacity"), layout.opacity.toInt().toString() + "%", layout.opacity, 0f..100f,
        enabled = enabled) { onLayout(layout.copy(opacity = it)) }
}
