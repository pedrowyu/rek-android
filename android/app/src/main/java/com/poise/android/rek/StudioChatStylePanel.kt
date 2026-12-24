package com.poise.android.rek
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp

@Composable
internal fun StudioChatStylePanel(style:StudioChatStyle,enabled:Boolean,t:(String,String)->String,onChange:(StudioChatStyle)->Unit) {
    SectionTitle(t("Estilo do chat","Chat style"))
    SelectBox(StudioChatPreset.values().map{it.name to t(it.pt,it.en)},style.preset.name,enabled) { id ->
        onChange(StudioChatStyle.fromPreset(StudioChatPreset.valueOf(id)).copy(filter=style.filter,showPlatform=style.showPlatform,showAuthor=style.showAuthor))
    }
    SelectBox(listOf("ALL" to t("Todas as plataformas","All platforms"),"YouTube" to "YouTube","Twitch" to "Twitch","Kick" to "Kick"),style.filter,enabled){onChange(style.copy(filter=it))}
    Toggle(t("Logo da plataforma","Platform logo"),null,style.showPlatform,enabled){onChange(style.copy(showPlatform=it))}
    Toggle(t("Nome do autor","Author name"),null,style.showAuthor,enabled){onChange(style.copy(showAuthor=it))}
    Level(t("Tamanho do texto","Text size"),"${(style.fontScale*100).toInt()}%",style.fontScale,.65f..1.6f,enabled=enabled){onChange(style.copy(fontScale=it))}
    Level(t("Opacidade do fundo","Background opacity"),"${style.backgroundOpacity.toInt()}%",style.backgroundOpacity,0f..100f,enabled=enabled){onChange(style.copy(backgroundOpacity=it))}
    @Composable fun ColorInput(label:String,current:String,apply:(String)->Unit){
        var raw by remember(current){mutableStateOf(current)}
        OutlinedTextField(raw,{v->raw=v.take(7);if(raw.matches(Regex("#[0-9a-fA-F]{6}")))apply(raw)},label={Text(label)},singleLine=true,
            enabled=enabled,modifier=Modifier.fillMaxWidth(),isError=!raw.matches(Regex("#[0-9a-fA-F]{6}")))
    }
    ColorInput(t("Cor do fundo (#RRGGBB)","Background color (#RRGGBB)"),style.background){onChange(style.copy(background=it))}
    ColorInput(t("Cor do texto","Text color"),style.foreground){onChange(style.copy(foreground=it))}
    ColorInput(t("Cor do autor","Author color"),style.accent){onChange(style.copy(accent=it))}
    Text(t("Estilo salvo por camada. Duplique para criar variantes.","Style saved per layer. Duplicate to create variants."),color=Rek.Sub,fontSize=12.sp)
}
