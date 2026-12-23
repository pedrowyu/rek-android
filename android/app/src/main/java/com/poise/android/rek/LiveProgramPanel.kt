package com.poise.android.rek

import android.content.Intent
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
import kotlinx.coroutines.withContext

@Composable
internal fun LiveProgramSetup(peers: List<CompanionPeer>, selected: String?, cameraPeer: String?,
    editable: Boolean, onPeer: (String?) -> Unit,t: (String,String) -> String) {
    val eligible = peers.filter { cameraPeer == null || it.id == cameraPeer }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Rek.CardHigh)
        .border(1.dp,Rek.Line,RoundedCornerShape(18.dp)).padding(12.dp),verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Program Monitor",color = Rek.Text,fontWeight = FontWeight.Bold,fontSize = 18.sp)
        if (eligible.isEmpty() && selected == null) Text(t("Pareie um Companion para compartilhar a composição.","Pair a Companion to share the composition."),
            color = Rek.Sub,fontSize = 12.sp)
        else {
            val options = listOf("" to t("Desligado","Off")) + eligible.map { it.id to (it.name + " · " + it.address) } +
                if (selected != null && eligible.none { it.id == selected }) listOf(selected to t("Desconectado","Disconnected")) else emptyList()
            SelectBox(options,selected.orEmpty(),editable) { onPeer(it.ifBlank { null }) }
        }
        if (selected != null) Text(t("Prévia da composição real, sem áudio. O dispositivo escolhido poderá ver tudo que aparecer na live. Nesta beta, câmera e monitor precisam usar o mesmo Companion.",
            "Actual composition preview, no audio. The selected device can see everything shown in the broadcast. In this beta camera and monitor must use the same Companion."),
            color = Rek.Sub,fontSize = 12.sp)
    }
}

@Composable
internal fun LiveProgramRuntimePanel(state: LiveStatus,t: (String,String) -> String) {
    if (state.programStatus == "off") return
    val context = LocalContext.current
    fun command(name: String) {
        context.startService(Intent(context,RekLiveService::class.java)
            .setAction(RekLiveService.PROGRAM).putExtra("command",name))
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Rek.CardHigh)
        .border(1.dp,Rek.Line,RoundedCornerShape(18.dp)).padding(12.dp),verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Program Monitor",color = Rek.Text,fontWeight = FontWeight.Bold,fontSize = 18.sp)
        state.programPeerName?.let { Text(it,color = Rek.Sub,fontSize = 12.sp) }
        Text(when(state.programStatus) {
            "enabled" -> t("Prévia autorizada · sob demanda","Preview authorized · on demand")
            "hidden" -> t("Envio da prévia pausado","Preview sharing paused")
            "waiting" -> t("Aguardando conexão da live","Waiting for broadcast")
            "disconnected" -> t("Companion desconectado","Companion disconnected")
            else -> t("Prévia indisponível","Preview unavailable")
        },color = if (state.programStatus == "enabled") Rek.Green else Rek.Sub,fontSize = 13.sp)
        if (state.programStatus in listOf("enabled","hidden")) {
            ActionButton(if (state.programStatus == "hidden") t("Autorizar prévia","Allow preview") else t("Pausar prévia","Pause preview"),
                Modifier.fillMaxWidth()) { command(if (state.programStatus == "hidden") "show" else "hide") }
            ActionButton(t("Desconectar Companion","Disconnect Companion"),Modifier.fillMaxWidth()) { command("disconnect") }
        }
        Text(t("Até 320 px no lado maior e 3 FPS · sem áudio · não é o player público.",
            "Up to 320 px on the longest side and 3 FPS · no audio · not public playback."),color = Rek.Sub,fontSize = 12.sp)
    }
}

@Composable
internal fun CompanionProgramPanel(client: CompanionClient,state: CompanionClientState,t: (String,String) -> String) {
    SectionTitle("Program Monitor")
    Toggle(t("Assistir à composição","Watch composition"),
        t("Prévia local autorizada pelo host, sem áudio.","Local preview authorized by the host, no audio."),
        state.programRequested,true) { client.requestProgram(it) }
    if (state.programRequested) {
        val bitmap by produceState<Bitmap?>(null,client) {
            var last: CompanionCameraFrame? = null
            while (true) {
                val frame = client.program.value?.takeIf { SystemClock.elapsedRealtime()-it.receivedAt in 0L..1200L }
                if (frame !== last) {
                    last = frame
                    val decoded = if (frame == null) null else withContext(Dispatchers.Default) {
                        runCatching { frame.bitmap() }.getOrNull()
                    }
                    value = if (frame != null && client.program.value != null && client.state.value.programRequested) decoded else null
                }
                delay(120)
            }
        }
        Box(Modifier.fillMaxWidth().height(190.dp).clip(RoundedCornerShape(12.dp)).background(Rek.Black)
            .border(1.dp,Rek.Line,RoundedCornerShape(12.dp)),contentAlignment = Alignment.Center) {
            val image = bitmap
            if (image != null) Image(image.asImageBitmap(),t("Composição da live","Broadcast composition"),
                modifier = Modifier.fillMaxSize(),contentScale = ContentScale.Fit)
            else Text(t("Aguardando prévia autorizada…","Waiting for authorized preview…"),color = Rek.Sub,fontSize = 12.sp)
        }
        Text(t("Monitor sem áudio. O envio de câmera pode continuar simultaneamente.","Muted monitor. Camera sharing can continue simultaneously."),
            color = Rek.Sub,fontSize = 12.sp)
    }
}
