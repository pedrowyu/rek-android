package com.poise.android.rek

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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.os.SystemClock
import kotlinx.coroutines.delay

/** Foreground-only pairing test. No persistent service, media or remote commands yet. */
internal class CompanionWorkspace {
    var host by mutableStateOf<CompanionHost?>(null)
        private set
    var client by mutableStateOf<CompanionClient?>(null)
        private set

    fun host(address: String) {
        close()
        host = CompanionHost(address).also { it.start() }
    }

    fun join(invite: CompanionInvite,name: String) {
        close()
        client = CompanionClient(invite,name).also { it.start() }
    }

    fun close() {
        host?.close(); host = null
        client?.close(); client = null
    }
}

@Composable
internal fun CompanionPanel(workspace: CompanionWorkspace, enabled: Boolean, t: (String,String) -> String) {
    var expanded by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf("host") }
    var addresses by remember { mutableStateOf(emptyList<CompanionAddress>()) }
    var selected by remember { mutableStateOf("") }
    var invite by remember { mutableStateOf("") }
    var deviceName by remember { mutableStateOf("Companion") }
    val clipboard = LocalClipboardManager.current
    val host = workspace.host
    val client = workspace.client
    val running = host != null || client != null

    LaunchedEffect(expanded,enabled) {
        if (expanded && enabled) {
            addresses = CompanionNetworks.addresses()
            if (addresses.none { it.ip == selected }) selected = addresses.firstOrNull()?.ip.orEmpty()
        }
        if (!enabled) workspace.close()
    }
    DisposableEffect(workspace) { onDispose { workspace.close() } }

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Rek.Card)
        .border(1.dp,Rek.Line,RoundedCornerShape(20.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("REK Companion",color = Rek.Text,fontSize = 20.sp,fontWeight = FontWeight.Bold)
            Badge("BETA",Rek.Accent)
        }
        Text(t("Pareamento local entre celulares, com criptografia e aprovação do host.",
            "Local pairing between phones with encryption and host approval."),color = Rek.Sub,fontSize = 13.sp)
        if (!enabled) Text(t("O teste de pareamento requer que a gravação e a live estejam encerradas.",
            "The pairing test requires recording and streaming to be stopped."),color = Rek.Amber,fontSize = 12.sp)
        ActionButton(if (expanded) t("Fechar painel", "Close panel") else t("Abrir Companion","Open Companion"),
            Modifier.fillMaxWidth(),enabled = enabled || expanded) {
            expanded = !expanded
            if (!expanded) { workspace.close(); invite = "" }
        }
        if (expanded && enabled) {
            Segmented(listOf("host" to t("Principal","Host"),"client" to t("Companion","Companion")),
                mode,!running) { mode = it }
            Text(t("Conecte os aparelhos à mesma rede Wi-Fi ou hotspot. Nesta beta, mantenha o painel aberto; câmera, preview e chat ainda não estão disponíveis.",
                "Connect the devices to the same Wi-Fi or hotspot. Keep this panel open in this beta; camera, preview and chat are not yet available."),
                color = Rek.Sub,fontSize = 12.sp)
            if (mode == "host") {
                if (host == null) {
                    if (addresses.isEmpty()) Text(t("Nenhum endereço local disponível.","No local address available."),
                        color = Rek.Amber,fontSize = 12.sp)
                    else SelectBox(addresses.map { it.ip to (it.ip + " · " + it.network) },selected,true) { selected = it }
                    ActionButton(t("Atualizar redes","Refresh networks"),Modifier.fillMaxWidth()) {
                        addresses = CompanionNetworks.addresses()
                        if (addresses.none { it.ip == selected }) selected = addresses.firstOrNull()?.ip.orEmpty()
                    }
                    ActionButton(t("Abrir sessão segura","Open secure session"),Modifier.fillMaxWidth(),
                        enabled = selected.isNotBlank(),primary = true) { workspace.host(selected) }
                } else {
                    val state by host.state.collectAsState()
                    var now by remember(host) { mutableStateOf(SystemClock.elapsedRealtime()) }
                    LaunchedEffect(host) { while (true) { delay(500); now = SystemClock.elapsedRealtime() } }
                    Text(when(state.phase) {
                        "ready" -> t("Sessão segura aberta","Secure session open")
                        "error" -> t("Falha ao abrir sessão","Unable to open session")
                        "closed" -> t("Sessão encerrada","Session closed")
                        else -> t("Preparando conexão…","Preparing connection…")
                    },color = if (state.phase == "ready") Rek.Green else if (state.phase == "error") Rek.Amber else Rek.Sub,
                        fontSize = 13.sp)
                    val code = state.invite
                    if (code != null && state.expiresAt > now) {
                        val seconds = ((state.expiresAt-now+999)/1000).coerceAtLeast(0)
                        Text(t("Convite de uso único · ","One-use invite · ") + seconds + " s",
                            color = Rek.Accent,fontSize = 12.sp)
                        Text(t("Copie o convite e transfira apenas para o aparelho que deseja autorizar.",
                            "Copy the invite and transfer it only to the device you intend to authorize."),
                            color = Rek.Sub,fontSize = 12.sp)
                        ActionButton(t("Copiar convite privado","Copy private invitation"),Modifier.fillMaxWidth()) {
                            clipboard.setText(AnnotatedString(code.encode()))
                        }
                    }
                    if (state.phase == "ready") ActionButton(t("Gerar novo convite","New invitation"),Modifier.fillMaxWidth()) { host.newInvite() }
                    SectionTitle(t("Dispositivos","Devices"))
                    if (state.peers.isEmpty()) Text(t("Nenhum dispositivo conectado.","No connected devices."),
                        color = Rek.Sub,fontSize = 12.sp)
                    state.peers.forEach { peer ->
                        key(peer.id) {
                            Column(Modifier.fillMaxWidth().background(Rek.CardHigh,RoundedCornerShape(12.dp)).padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(peer.name,color = Rek.Text,fontWeight = FontWeight.Medium)
                                Text(peer.address + " · " + if (peer.status == "pending")
                                    t("Aguardando aprovação","Awaiting approval") else t("Conectado","Connected"),
                                    color = Rek.Sub,fontSize = 12.sp)
                                if (peer.status == "pending") Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ActionButton(t("Aprovar","Approve"),Modifier.weight(1f),primary = true) { host.approve(peer.id,true) }
                                    ActionButton(t("Recusar","Deny"),Modifier.weight(1f)) { host.approve(peer.id,false) }
                                } else ActionButton(t("Revogar conexão","Revoke connection"),Modifier.fillMaxWidth()) { host.revoke(peer.id) }
                            }
                        }
                    }
                    ActionButton(t("Encerrar sessão","Close session"),Modifier.fillMaxWidth()) { workspace.close() }
                }
            } else {
                if (client == null) {
                    OutlinedTextField(value = deviceName,onValueChange = { deviceName = it.take(48) },
                        label = { Text(t("Nome do dispositivo","Device name")) },singleLine = true,
                        modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = invite,onValueChange = { invite = it.take(160) },
                        label = { Text(t("Convite privado","Private invitation")) },
                        placeholder = { Text("rek1:…") },singleLine = true,modifier = Modifier.fillMaxWidth(),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                    val parsed = remember(invite) { CompanionInvite.parse(invite) }
                    if (parsed != null) Text(t("Host: ","Host: ") + parsed.address,color = Rek.Sub,fontSize = 12.sp)
                    else if (invite.isNotBlank()) Text(t("Convite inválido","Invalid invitation"),color = Rek.Amber,fontSize = 12.sp)
                    ActionButton(t("Solicitar conexão","Request connection"),Modifier.fillMaxWidth(),primary = true,
                        enabled = parsed != null) {
                        CompanionInvite.parse(invite)?.let { workspace.join(it,deviceName) }
                        invite = ""
                    }
                } else {
                    val state by client.state.collectAsState()
                    Text(when(state.phase) {
                        "approval" -> t("Aguardando aprovação do host…","Waiting for host approval…")
                        "connected" -> t("Conectado com TLS","Connected with TLS")
                        "denied" -> t("Convite expirado ou conexão recusada","Expired invitation or denied")
                        "disconnected" -> t("Conexão perdida","Connection lost")
                        "error" -> t("Não foi possível conectar com segurança","Secure connection failed")
                        else -> t("Conectando…","Connecting…")
                    },color = if (state.phase == "connected") Rek.Green else if (state.phase in listOf("error","denied","disconnected")) Rek.Amber else Rek.Sub,fontSize = 14.sp)
                    state.rttMs?.let { Text(t("Latência de controle: ","Control round trip: ") + it + " ms",
                        color = Rek.Accent,fontSize = 13.sp) }
                    ActionButton(t("Desconectar","Disconnect"),Modifier.fillMaxWidth()) { workspace.close() }
                }
            }
        }
    }
}
