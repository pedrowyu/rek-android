package com.poise.android.rek
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp

@Composable
internal fun LiveControlRuntimePanel(state: LiveStatus,t: (String,String) -> String) {
    if (!state.remoteControls) return
    val context = LocalContext.current
    SectionTitle(t("Controle remoto autorizado","Remote control authorized"))
    ActionButton(t("Revogar controle remoto","Revoke remote control"),Modifier.fillMaxWidth()) {
        context.startService(Intent(context,RekLiveService::class.java).setAction(RekLiveService.CONTROL).putExtra("command","revoke"))
    }
}
@Composable
internal fun CompanionRemoteControlPanel(client: CompanionClient,state: CompanionClientState,t: (String,String) -> String) {
    if (!state.controlsAllowed) return
    SectionTitle(t("Controle remoto","Remote control"))
    val ready = state.controlResult != "pending"
    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ActionButton(t("Silenciar master","Mute master"),Modifier.weight(1f),enabled = ready) { client.requestControl("mute") }
        ActionButton(t("Ativar master","Unmute master"),Modifier.weight(1f),enabled = ready) { client.requestControl("unmute") }
    }
    LiveSceneKind.values().forEach { scene ->
        ActionButton(scene.label(t("pt","en") == "pt"),Modifier.fillMaxWidth(),enabled = ready) { client.requestControl("scene:"+scene.name) }
    }
    Text(when(state.controlResult) {
        "sent" -> t("Comando recebido pelo host; confira o monitor.","Command received by host; check monitor.")
        "denied" -> t("Comando recusado.","Command denied.")
        "pending" -> t("Enviando…","Sending…")
        else -> t("Apenas cenas salvas e mute master.","Saved scenes and master mute only.")
    },color = Rek.Sub,fontSize = 12.sp)
}
