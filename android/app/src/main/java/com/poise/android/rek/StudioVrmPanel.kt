package com.poise.android.rek
import androidx.compose.runtime.Composable
import androidx.compose.material3.Text
import androidx.compose.ui.unit.sp

@Composable
internal fun StudioVrmPanel(value:StudioVrmSettings,enabled:Boolean,t:(String,String)->String,onChange:(StudioVrmSettings)->Unit){
    SectionTitle(t("Expressões VRM","VRM expressions"))
    SelectBox(listOf("none" to t("Sem expressão","No expression"),"happy" to t("Feliz","Happy"),"angry" to t("Raiva","Angry"),"sad" to t("Triste","Sad"),"relaxed" to t("Relaxado","Relaxed"),"surprised" to t("Surpresa","Surprised"),"neutral" to t("Neutro","Neutral")),value.expression,enabled){onChange(value.copy(expression=it))}
    Level(t("Intensidade","Intensity"),"${(value.strength*100).toInt()}%",value.strength,0f..1f,enabled=enabled){onChange(value.copy(strength=it))}
    Toggle(t("Piscar automaticamente","Automatic blinking"),null,value.blink,enabled){onChange(value.copy(blink=it))}
    Toggle(t("Mover boca pela voz","Voice-driven mouth"),null,value.lips,enabled){onChange(value.copy(lips=it))}
    if(value.lips)Level(t("Intensidade labial","Mouth intensity"),"${(value.lipStrength*100).toInt()}%",value.lipStrength,0f..1f,enabled=enabled){onChange(value.copy(lipStrength=it))}
    SectionTitle(t("Física VRM · Beta","VRM physics · Beta"))
    Toggle(t("Spring Bones","Spring Bones"),t("Simulação de cadeias de cabelo e acessórios.","Hair and accessory chain simulation."),value.spring,enabled){onChange(value.copy(spring=it))}
    if(value.spring)Level(t("Intensidade da física","Physics strength"),"${(value.springStrength*100).toInt()}%",value.springStrength,0f..1f,enabled=enabled){onChange(value.copy(springStrength=it))}
    Text(t("Requer um modelo com cadeias Spring Bones; a compatibilidade depende do modelo e do aparelho.","Requires a model with Spring Bones chains; compatibility depends on the model and device."),color=Rek.Sub,fontSize=12.sp)
    Text(t("Só produz movimento se o modelo tiver as expressões correspondentes.","Only moves when the model contains the corresponding expressions."),color=Rek.Sub,fontSize=12.sp)
}
