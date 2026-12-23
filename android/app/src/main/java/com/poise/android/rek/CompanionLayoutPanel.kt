package com.poise.android.rek

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

@Composable
internal fun CompanionLayoutPanel(client: CompanionClient,state: CompanionClientState,t: (String,String) -> String) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("rek_companion_layout",Context.MODE_PRIVATE) }
    var layout by remember(prefs) { mutableStateOf(CompanionLayoutConfig.fromStored(
        prefs.getString("mode",null),prefs.getInt("height",190),
        prefs.getBoolean("camera_first",false),prefs.getBoolean("wide_split",true))) }
    var customize by remember { mutableStateOf(false) }
    fun change(value: CompanionLayoutConfig) {
        val clean = value.sanitized()
        layout = clean
        prefs.edit().putString("mode",clean.mode.name).putInt("height",clean.heightDp)
            .putBoolean("camera_first",clean.cameraFirst).putBoolean("wide_split",clean.wideSplit).apply()
    }
    SectionTitle(t("Área de trabalho","Workspace"))
    SelectBox(listOf(
        CompanionLayoutMode.SPLIT.name to t("Câmera + monitor","Camera + monitor"),
        CompanionLayoutMode.PROGRAM.name to t("Monitor em destaque","Monitor focus"),
        CompanionLayoutMode.CAMERA.name to t("Câmera em destaque","Camera focus"),
        CompanionLayoutMode.CONTROLS.name to t("Apenas controles","Controls only")),
        layout.mode.name,true) { value ->
        CompanionLayoutMode.values().firstOrNull { it.name == value }?.let { change(layout.copy(mode = it)) }
    }
    Toggle(t("Assistir à composição","Watch composition"),
        t("Prévia autorizada pelo host, sem áudio.","Preview authorized by the host, no audio."),
        state.programRequested,true) { client.requestProgram(it) }
    if (state.programRequested && !layout.mode.showProgram)
        Text(t("Monitor solicitado · prévia oculta neste layout.",
            "Monitor requested · preview hidden in this layout."),color = Rek.Sub,fontSize = 12.sp)
    if (state.cameraStatus in listOf("opening","sending") && !layout.mode.showCamera)
        Text(t("CÂMERA ATIVA · prévia oculta. Use Parar envio da câmera abaixo.",
            "CAMERA ACTIVE · preview hidden. Use Stop camera sharing below."),color = Rek.Red,fontSize = 12.sp)
    ActionButton(if (customize) t("Fechar ajustes do layout","Close layout settings") else t("Personalizar layout","Customize layout"),
        Modifier.fillMaxWidth()) { customize = !customize }
    if (customize) {
        Level(t("Altura das prévias","Preview height"),layout.heightDp.toString()+" dp",
            layout.heightDp.toFloat(),120f..320f,enabled = true) { change(layout.copy(heightDp = it.toInt())) }
        if (layout.mode == CompanionLayoutMode.SPLIT) {
            Toggle(t("Câmera primeiro","Camera first"),null,layout.cameraFirst,true) { change(layout.copy(cameraFirst = it)) }
            Toggle(t("Lado a lado em telas largas","Side by side on wide screens"),null,layout.wideSplit,true) {
                change(layout.copy(wideSplit = it))
            }
        }
        ActionButton(t("Restaurar layout padrão","Reset layout"),Modifier.fillMaxWidth()) { change(CompanionLayoutConfig()) }
    }
    val program: @Composable (Modifier) -> Unit = { modifier ->
        CompanionPreviewSurface(client.program,state.programRequested,
            "Program Monitor",t("Aguardando prévia autorizada…","Waiting for authorized preview…"),
            layout.heightDp,modifier)
    }
    val camera: @Composable (Modifier) -> Unit = { modifier ->
        CompanionPreviewSurface(client.localCamera,state.cameraStatus in listOf("opening","sending"),
            t("Minha câmera","My camera"),t("Câmera desligada ou aguardando vídeo…","Camera off or waiting for video…"),
            layout.heightDp,modifier)
    }
    when (layout.mode) {
        CompanionLayoutMode.PROGRAM -> program(Modifier.fillMaxWidth())
        CompanionLayoutMode.CAMERA -> camera(Modifier.fillMaxWidth())
        CompanionLayoutMode.CONTROLS -> Text(t("Modo compacto: sem prévias locais.","Compact mode: no local previews."),
            color = Rek.Sub,fontSize = 12.sp)
        CompanionLayoutMode.SPLIT -> BoxWithConstraints(Modifier.fillMaxWidth()) {
            val first = if (layout.cameraFirst) camera else program
            val second = if (layout.cameraFirst) program else camera
            if (layout.wideSplit && maxWidth >= 500.dp) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                first(Modifier.weight(1f)); second(Modifier.weight(1f))
            } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                first(Modifier.fillMaxWidth()); second(Modifier.fillMaxWidth())
            }
        }
    }
    CompanionChatPanel(client,state,t)
    CompanionRemoteControlPanel(client,state,t)
    Text(t("Alterar o layout não inicia nem encerra o envio de vídeo.",
        "Changing layout does not start or stop video sharing."),color = Rek.Sub,fontSize = 12.sp)
}

@Composable
private fun CompanionPreviewSurface(frames: StateFlow<CompanionCameraFrame?>,enabled: Boolean,
    title: String,placeholder: String,height: Int,modifier: Modifier) {
    Column(modifier,verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title,color = Rek.Text,fontSize = 13.sp,fontWeight = FontWeight.Medium)
        val bitmap by produceState<Bitmap?>(null,frames,enabled) {
            value = null
            if (!enabled) return@produceState
            var last: CompanionCameraFrame? = null
            while (true) {
                val frame = frames.value?.takeIf { SystemClock.elapsedRealtime()-it.receivedAt in 0L..1200L }
                if (frame !== last) {
                    last = frame
                    val decoded = if (frame == null) null else withContext(Dispatchers.Default) {
                        runCatching { frame.bitmap() }.getOrNull()
                    }
                    value = if (frame != null && frames.value != null) decoded else null
                }
                delay(200)
            }
        }
        Box(Modifier.fillMaxWidth().height(height.dp).clip(RoundedCornerShape(12.dp)).background(Rek.Black)
            .border(1.dp,Rek.Line,RoundedCornerShape(12.dp)),contentAlignment = Alignment.Center) {
            val image = bitmap
            if (image != null && enabled) Image(image.asImageBitmap(),title,modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit)
            else Text(placeholder,color = Rek.Sub,fontSize = 12.sp,modifier = Modifier.padding(8.dp))
        }
    }
}
