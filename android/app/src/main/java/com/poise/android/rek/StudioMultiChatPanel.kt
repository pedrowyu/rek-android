package com.poise.android.rek

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.sp

@Composable
internal fun StudioMultiChatSetup(d:StudioMultiChatDraft,editable:Boolean,monitor:Boolean,t:(String,String)->String) {
    Text(t("Combine chats de uma ou mais plataformas. Não inicia outras transmissões.","Combine chats from one or more platforms. Does not start other broadcasts."),color=Rek.Sub,fontSize=12.sp)
    Toggle("YouTube",null,d.youtube.value,editable){d.youtube.value=it;if(!it){d.youtubeVideo.value="";d.youtubeKey.value=""}}
    if(d.youtube.value){
        OutlinedTextField(d.youtubeVideo.value,{d.youtubeVideo.value=it.take(32)},label={Text(t("ID do vídeo","Video ID"))},singleLine=true,enabled=editable,modifier=Modifier.fillMaxWidth())
        OutlinedTextField(d.youtubeKey.value,{d.youtubeKey.value=it.take(128)},label={Text("YouTube Data API")},singleLine=true,enabled=editable,modifier=Modifier.fillMaxWidth(),visualTransformation=PasswordVisualTransformation())
    }
    Toggle("Twitch",null,d.twitch.value,editable){d.twitch.value=it;if(!it){d.twitchChannel.value="";d.twitchLogin.value="";d.twitchToken.value=""}}
    if(d.twitch.value){
        OutlinedTextField(d.twitchChannel.value,{d.twitchChannel.value=it.take(32)},label={Text(t("Canal","Channel"))},singleLine=true,enabled=editable,modifier=Modifier.fillMaxWidth())
        OutlinedTextField(d.twitchLogin.value,{d.twitchLogin.value=it.take(32)},label={Text(t("Seu login Twitch","Your Twitch login"))},singleLine=true,enabled=editable,modifier=Modifier.fillMaxWidth())
        OutlinedTextField(d.twitchToken.value,{d.twitchToken.value=it.take(256)},label={Text("OAuth · chat:read")},singleLine=true,enabled=editable,modifier=Modifier.fillMaxWidth(),visualTransformation=PasswordVisualTransformation())
    }
    Toggle("Kick",t("Relay HTTPS próprio (beta)","Self-hosted HTTPS relay (beta)"),d.kick.value,editable){d.kick.value=it;if(!it){d.kickUrl.value="";d.kickToken.value=""}}
    if(d.kick.value){
        OutlinedTextField(d.kickUrl.value,{d.kickUrl.value=it.take(500)},label={Text(t("URL HTTPS do relay","Relay HTTPS URL"))},singleLine=true,enabled=editable,modifier=Modifier.fillMaxWidth())
        OutlinedTextField(d.kickToken.value,{d.kickToken.value=it.take(256)},label={Text(t("Token de leitura do relay","Relay read token"))},singleLine=true,enabled=editable,modifier=Modifier.fillMaxWidth(),visualTransformation=PasswordVisualTransformation())
        Text(t("Requer relay de confiança com webhook oficial Kick. Não há servidor padrão disponível.","Requires trusted relay with official Kick webhook. No default server is available."),color=Rek.Amber,fontSize=12.sp)
    }
    if(d.enabled()&&d.config()==null) Text(t("Complete os dados das plataformas selecionadas.","Complete the selected platform credentials."),color=Rek.Amber,fontSize=12.sp)
    Text(t("Credenciais apenas na memória. Chat público, somente leitura.","Memory-only credentials. Public chat, read only.")+(if(monitor)t(" Companion autorizado também recebe mensagens."," Authorized Companion also receives messages.")else ""),color=Rek.Sub,fontSize=12.sp)
}
