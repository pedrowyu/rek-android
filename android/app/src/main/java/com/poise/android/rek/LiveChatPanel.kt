package com.poise.android.rek

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private fun chatStatus(code: String,t: (String,String) -> String) = when (code) {
    "active" -> t("Chat conectado","Chat connected")
    "waiting" -> t("Aguardando chat da live","Waiting for live chat")
    "quota" -> t("Limite da API atingido","API quota reached")
    "ended" -> t("Chat encerrado ou indisponível","Chat ended or unavailable")
    "error" -> t("Erro na API · confira ID, chave e permissões","API error · check ID, key and permissions")
    else -> t("Chat não autorizado ou desligado","Chat not authorized or off")
}

@Composable
internal fun LiveChatSetup(enabled: Boolean,platform: String,video: String,login: String,key: String,hasMonitor: Boolean,editable: Boolean,
    onEnabled: (Boolean) -> Unit,onPlatform: (String) -> Unit,onVideo: (String) -> Unit,onLogin: (String) -> Unit,
    onKey: (String) -> Unit,t: (String,String) -> String) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Rek.CardHigh)
        .border(1.dp,Rek.Line,RoundedCornerShape(18.dp)).padding(12.dp),verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(t("Chat da live","Live chat"),color = Rek.Text,fontSize = 18.sp,fontWeight = FontWeight.Bold)
        Toggle(t("Ativar chat da live","Enable live chat"),
            t("Somente leitura · fonte de chat e monitor opcional","Read only · chat source and optional monitor"),
            enabled,editable,onEnabled)
        Text(if(hasMonitor) t("O chat também será compartilhado com o Companion autorizado.","Chat will also be shared with the authorized Companion.") else t("O Companion é opcional. Adicione uma camada de Chat à cena para exibir mensagens no vídeo.","Companion is optional. Add a Chat layer to a scene to display messages in the video."),color=Rek.Sub,fontSize=12.sp)
        if (enabled) {
            SelectBox(listOf("youtube" to "YouTube","twitch" to "Twitch"),platform,editable,onPlatform)
            OutlinedTextField(value = video,onValueChange = { onVideo(it.take(32)) },
                label = { Text(if (platform == "twitch") t("Canal Twitch","Twitch channel") else t("ID do vídeo da live","Live video ID")) },singleLine = true,
                enabled = editable,modifier = Modifier.fillMaxWidth())
            if (platform == "twitch") OutlinedTextField(value = login,onValueChange = { onLogin(it.take(32)) },
                label = { Text(t("Seu login Twitch","Your Twitch login")) },singleLine = true,
                enabled = editable,modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = key,onValueChange = { onKey(it.take(256)) },
                label = { Text(if (platform == "twitch") t("Token OAuth Twitch (chat:read)","Twitch OAuth token (chat:read)") else t("Chave da API YouTube Data v3","YouTube Data v3 API key")) },
                singleLine = true,enabled = editable,modifier = Modifier.fillMaxWidth(),
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            Text(if (platform == "twitch") t("Use seu próprio token de usuário com chat:read, obtido pela autenticação oficial Twitch. O token fica apenas na memória do host.",
                "Use your own user token with chat:read from official Twitch authentication. The token stays only in host memory.")
                else t("Use uma chave própria restrita à YouTube Data API. Não será salva nem enviada ao Companion. Chats privados ou exclusivos exigem OAuth.",
                "Use your own key restricted to YouTube Data API. It is not saved or sent to Companion. Private or members-only chats require OAuth."),
                color = Rek.Sub,fontSize = 12.sp)
            val valid = if (platform == "twitch") TwitchChatConfig.parse(video,login,key) != null else YouTubeChatConfig.parse(video,key) != null
            if (!valid) Text(t("Preencha os dados válidos da plataforma.","Enter valid platform credentials."),color = Rek.Amber,fontSize = 12.sp)
        }
    }
}

@Composable
internal fun LiveChatRuntimePanel(state: LiveStatus,t: (String,String) -> String) {
    if (state.chatStatus == "off") return
    val context = LocalContext.current
    SectionTitle(t("Chat da plataforma","Platform chat"))
    Text(chatStatus(state.chatStatus,t),color = if (state.chatStatus == "active") Rek.Green else Rek.Sub,fontSize = 13.sp)
    ActionButton(t("Desconectar chat","Disconnect chat"),Modifier.fillMaxWidth()) {
        context.startService(Intent(context,RekLiveService::class.java).setAction(RekLiveService.CHAT)
            .putExtra("command","stop"))
    }
}

@Composable
internal fun CompanionChatPanel(client: CompanionClient,state: CompanionClientState,t: (String,String) -> String) {
    SectionTitle(t("Chat da transmissão","Broadcast chat"))
    Toggle(t("Acompanhar chat","Watch chat"),t("YouTube / Twitch · somente leitura","YouTube / Twitch · read only"),
        state.chatRequested,true) { client.requestChat(it) }
    if (!state.chatRequested) return
    val snapshot by client.chat.collectAsState()
    Text(chatStatus(snapshot.status,t),color = if (snapshot.status == "active") Rek.Green else Rek.Sub,fontSize = 13.sp)
    val scroll = rememberScrollState()
    LaunchedEffect(snapshot.messages) { scroll.scrollTo(scroll.maxValue) }
    Column(Modifier.fillMaxWidth().heightIn(max = 240.dp).clip(RoundedCornerShape(12.dp))
        .background(Rek.Black).border(1.dp,Rek.Line,RoundedCornerShape(12.dp)).padding(10.dp).verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (snapshot.messages.isEmpty()) Text(t("Nenhuma mensagem disponível.","No messages available."),color = Rek.Sub,fontSize = 12.sp)
        snapshot.messages.forEach { message ->
            Text(message.author,color = Rek.Accent,fontWeight = FontWeight.Medium,fontSize = 12.sp)
            Text(message.text,color = Rek.Text,fontSize = 13.sp)
        }
    }
    Text(t("Últimas 30 mensagens · sem histórico salvo · sem envio de mensagens.",
        "Latest 30 messages · no saved history · no message posting."),color = Rek.Sub,fontSize = 12.sp)
}
