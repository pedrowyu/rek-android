package com.poise.android.rek

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@Composable internal fun StudioScaleSelector(mode:StudioScaleMode,enabled:Boolean,t:(String,String)->String,onChange:(StudioScaleMode)->Unit){
    SectionTitle(t("Modo de encaixe","Fitting mode"))
    SelectBox(StudioScaleMode.values().map{it to it.label(t)},mode,enabled,onChange)
    Text(when(mode){
        StudioScaleMode.FIT->t("Mostra a imagem inteira; pode sobrar espaço.","Shows the entire image; may leave empty space.")
        StudioScaleMode.FILL->t("Ocupa todo o espaço, recortando as bordas sem deformar.","Fills the area, cropping edges without distortion.")
        StudioScaleMode.STRETCH->t("Preenche a largura e altura escolhidas, mesmo que a imagem fique esticada.","Fills the chosen width and height, even if the image is stretched.")
    },color=Rek.Sub,fontSize=12.sp)
}

@Composable internal fun StudioRectPanel(rect:StudioRect,enabled:Boolean,t:(String,String)->String,onChange:(StudioRect)->Unit){
    val r=rect.sanitized()
    fun pct(v:Float)="${(v*100f).roundToInt()}%"
    Level(t("Largura","Width"),pct(r.w),r.w,.02f..1f,enabled){onChange(r.copy(w=it).sanitized())}
    Level(t("Altura","Height"),pct(r.h),r.h,.02f..1f,enabled){onChange(r.copy(h=it).sanitized())}
    val spaceX=(1f-r.w).coerceAtLeast(0f)
    val spaceY=(1f-r.h).coerceAtLeast(0f)
    val posX=if(spaceX>0.0001f)r.x/spaceX else 0f
    val posY=if(spaceY>0.0001f)r.y/spaceY else 0f
    Level(t("Esquerda / direita","Left / right"),pct(posX),posX,0f..1f,enabled&&spaceX>.0001f){onChange(r.copy(x=it*spaceX).sanitized())}
    Level(t("Cima / baixo","Up / down"),pct(posY),posY,0f..1f,enabled&&spaceY>.0001f){onChange(r.copy(y=it*spaceY).sanitized())}
}

@Composable internal fun StudioCapturePanel(layout:StudioCaptureLayout,enabled:Boolean,t:(String,String)->String,onChange:(StudioCaptureLayout)->Unit){
    val c=layout.sanitized()
    StudioScaleSelector(c.mode,enabled,t){onChange(c.copy(mode=it))}
    SectionTitle(t("Rotação da captura","Capture rotation"))
    SelectBox(listOf(0 to t("Normal · 0°","Normal · 0°"),90 to "90°",180 to "180°",270 to "270°"),c.rotation,enabled){onChange(c.copy(rotation=it))}
    SectionTitle(t("Tamanho e posição da tela","Screen size and position"))
    StudioRectPanel(c.rect,enabled,t){onChange(c.copy(rect=it))}
    ActionButton(t("Tela inteira","Full canvas"),Modifier.fillMaxWidth(),enabled=enabled){onChange(c.copy(rect=StudioFraming.full))}
    ActionButton(t("Restaurar enquadramento","Reset framing"),Modifier.fillMaxWidth(),enabled=enabled){onChange(StudioCaptureLayout())}
}
