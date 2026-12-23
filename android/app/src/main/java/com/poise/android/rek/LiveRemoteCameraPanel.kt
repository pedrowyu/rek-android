package com.poise.android.rek

import android.content.Intent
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
internal fun LiveRemoteCameraSetup(peers: List<CompanionPeer>, selected: String?, layout: LiveLayerPlacement,
    editable: Boolean, onPeer: (String?) -> Unit, onLayout: (LiveLayerPlacement) -> Unit, t: (String,String) -> String) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Rek.CardHigh)
        .border(1.dp,Rek.Line,RoundedCornerShape(18.dp)).padding(12.dp),verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(t("Câmera remota","Remote camera"),color = Rek.Text,fontWeight = FontWeight.Bold,fontSize = 18.sp)
        if (peers.isEmpty()) Text(t("Pareie um Companion e autorize a câmera no painel acima.","Pair a Companion and allow camera in the panel above."),
            color = Rek.Sub,fontSize = 12.sp)
        if (peers.isNotEmpty() || selected != null) {
            val options = listOf("" to t("Desligada","Off")) +
                peers.map { it.id to (it.name + " · " + it.address) } +
                if (selected != null && peers.none { it.id == selected }) listOf(selected to t("Desconectada","Disconnected")) else emptyList()
            SelectBox(options,selected.orEmpty(),editable) { onPeer(it.ifBlank { null }) }
            if (selected != null) {
                RemotePlacementControls(layout,editable,onLayout,t)
                Text(t("Apenas um Companion nesta beta. No celular secundário, marque Permitir transmissão pública antes de iniciar a câmera. A imagem aparece em todas as cenas quando habilitada. Outras conexões serão encerradas ao iniciar.",
                    "One Companion in this beta. On the second phone, enable Allow public broadcast before starting the camera. The source appears in all scenes when enabled. Other peers disconnect at broadcast start."),
                    color = Rek.Sub,fontSize = 12.sp)
            }
        }
    }
}

@Composable
internal fun LiveRemoteCameraRuntimePanel(state: LiveStatus,t: (String,String) -> String) {
    if (state.remoteStatus == "off") return
    val context = LocalContext.current
    var layout by remember(state.remotePlacement) { mutableStateOf(state.remotePlacement) }
    fun command(name: String) {
        context.startService(Intent(context,RekLiveService::class.java)
            .setAction(RekLiveService.REMOTE_CAMERA).putExtra("command",name))
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Rek.CardHigh)
        .border(1.dp,Rek.Line,RoundedCornerShape(18.dp)).padding(12.dp),verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(t("Câmera remota","Remote camera"),color = Rek.Text,fontWeight = FontWeight.Bold,fontSize = 18.sp)
        state.remoteName?.let { Text(it,color = Rek.Sub,fontSize = 12.sp) }
        Text(when(state.remoteStatus) {
            "active" -> t("Recebendo vídeo autorizado","Receiving authorized video")
            "consent" -> t("Prévia apenas. Autorize a transmissão no Companion.","Preview only. Allow broadcast on the Companion.")
            "waiting" -> t("Aguardando vídeo · fonte oculta","Waiting for video · source hidden")
            "hidden" -> t("Fonte oculta · conexão mantida","Source hidden · connection retained")
            "disconnected" -> t("Companion desconectado · fonte oculta","Companion disconnected · source hidden")
            else -> t("Câmera remota indisponível","Remote camera unavailable")
        },color = if (state.remoteStatus == "active") Rek.Green else if (state.remoteStatus in listOf("unavailable","disconnected","consent")) Rek.Amber else Rek.Sub,fontSize = 13.sp)
        if (state.remoteStatus !in listOf("unavailable","disconnected")) {
            ActionButton(if (state.remoteStatus == "hidden") t("Mostrar fonte","Show source") else t("Ocultar fonte","Hide source"),
                Modifier.fillMaxWidth()) { command(if (state.remoteStatus == "hidden") "show" else "hide") }
            RemotePlacementControls(layout,true,{ layout = it },t)
            ActionButton(t("Aplicar ajustes","Apply settings"),Modifier.fillMaxWidth(),enabled = layout != state.remotePlacement) {
                context.startService(Intent(context,RekLiveService::class.java).setAction(RekLiveService.REMOTE_CAMERA)
                    .putExtra("command","apply").putExtra("x",layout.x).putExtra("y",layout.y)
                    .putExtra("size",layout.size).putExtra("opacity",layout.opacity))
            }
        }
        if (state.remoteStatus != "disconnected") ActionButton(t("Desconectar Companion","Disconnect Companion"),
            Modifier.fillMaxWidth()) { command("disconnect") }
    }
}

@Composable
private fun RemotePlacementControls(layout: LiveLayerPlacement,enabled: Boolean,
    onLayout: (LiveLayerPlacement) -> Unit,t: (String,String) -> String) {
    Level(t("Posição horizontal","Horizontal position"),layout.x.toInt().toString()+"%",layout.x,0f..100f,enabled = enabled) {
        onLayout(layout.copy(x = it))
    }
    Level(t("Posição vertical","Vertical position"),layout.y.toInt().toString()+"%",layout.y,0f..100f,enabled = enabled) {
        onLayout(layout.copy(y = it))
    }
    Level(t("Tamanho","Size"),layout.size.toInt().toString()+"%",layout.size,10f..100f,enabled = enabled) {
        onLayout(layout.copy(size = it))
    }
    Level(t("Opacidade","Opacity"),layout.opacity.toInt().toString()+"%",layout.opacity,0f..100f,enabled = enabled) {
        onLayout(layout.copy(opacity = it))
    }
}
