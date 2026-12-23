package com.poise.android.rek

import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LiveAvatarSetup(enabled: Boolean, config: LiveAvatarConfig, editable: Boolean,
    voiceAvailable: Boolean, onEnabled: (Boolean) -> Unit, onConfig: (LiveAvatarConfig) -> Unit,
    onReady: (Boolean) -> Unit, onImporting: (Boolean) -> Unit, t: (String, String) -> String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var importing by remember { mutableStateOf<AvatarPose?>(null) }
    var error by remember { mutableStateOf(false) }
    var idle by remember { mutableStateOf<Bitmap?>(null) }
    var talk by remember { mutableStateOf<Bitmap?>(null) }
    var loading by remember { mutableStateOf(true) }
    var previewTalking by remember { mutableStateOf(false) }
    LaunchedEffect(revision) {
        loading = true
        onReady(false)
        val poses = withContext(Dispatchers.IO) {
            LiveAvatarAssets.load(context.applicationContext, AvatarPose.IDLE) to
                LiveAvatarAssets.load(context.applicationContext, AvatarPose.TALK)
        }
        idle = poses.first
        talk = poses.second
        loading = false
        onReady(idle != null && talk != null)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val pose = importing
        if (uri == null || pose == null) {
            importing = null
            onImporting(false)
        } else scope.launch {
            try {
                check(!RekLiveService.state.value.busy) { "Broadcast active" }
                withContext(Dispatchers.IO) {
                    LiveAvatarAssets.importImage(context.applicationContext, pose, uri)
                }
                onReady(false)
                revision++
                error = false
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
            finally { importing = null; onImporting(false) }
        }
    }
    val canEdit = editable && importing == null
    fun choose(pose: AvatarPose) {
        importing = pose
        onImporting(true)
        error = false
        try { picker.launch("image/png") }
        catch (_: Exception) { error = true; importing = null; onImporting(false) }
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Rek.CardHigh)
        .border(1.dp, Rek.Line, RoundedCornerShape(18.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (config.tracking) "VTuber 2D Lite" else "PNGTuber", color = Rek.Text, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Toggle(t("Incluir avatar", "Include avatar"),
            t("Duas expressões que reagem à sua voz.", "Two poses that react to your voice."),
            enabled, canEdit, onEnabled)
        if (enabled) {
            Toggle(t("Rastreamento facial (VTuber Lite)", "Face tracking (VTuber Lite)"),
                t("Android 11+. A câmera frontal movimenta os PNGs; somente o avatar entra na composição.",
                    "Android 11+. The front camera moves the PNGs; only the avatar enters the composition."),
                config.tracking, canEdit && Build.VERSION.SDK_INT >= 30) { onConfig(config.copy(tracking = it)) }
            if (config.tracking) Text(t("Ao iniciar, olhe para a câmera em posição neutra. Movimento 2D básico, sem rig Live2D/VRM ou detecção de piscadas.",
                "Start facing the camera in a neutral pose. Basic 2D motion, no Live2D/VRM rig or blink detection."),
                color = Rek.Sub, fontSize = 12.sp)
            val preview = if (previewTalking) talk else idle
            Box(Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(12.dp))
                .background(Rek.Black).border(1.dp, Rek.Line, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center) {
                if (preview != null) Image(preview.asImageBitmap(), t("Prévia do avatar", "Avatar preview"),
                    modifier = Modifier.fillMaxSize().padding(8.dp), contentScale = ContentScale.Fit)
                else Text(if (loading) t("Carregando…", "Loading…") else t("Importe um PNG", "Import a PNG"),
                    color = Rek.Sub, fontSize = 12.sp)
            }
            Segmented(listOf(false to t("Em silêncio", "Idle"), true to t("Falando", "Talking")),
                previewTalking, canEdit) { previewTalking = it }
            ActionButton(if (idle == null) t("Importar PNG em silêncio", "Import idle PNG")
                else t("Trocar PNG em silêncio", "Replace idle PNG"), Modifier.fillMaxWidth(),
                enabled = canEdit && !loading) { choose(AvatarPose.IDLE) }
            ActionButton(if (talk == null) t("Importar PNG falando", "Import talking PNG")
                else t("Trocar PNG falando", "Replace talking PNG"), Modifier.fillMaxWidth(),
                enabled = canEdit && !loading) { choose(AvatarPose.TALK) }
            if (importing != null) Text(t("Importando imagem…", "Importing image…"), color = Rek.Sub, fontSize = 12.sp)
            if (error) Text(t("Não foi possível importar. Use um PNG de até 16 MB.",
                "Import failed. Use a PNG up to 16 MB."), color = Rek.Amber, fontSize = 12.sp)
            if (idle == null || talk == null) Text(t("Importe as duas expressões antes de iniciar.",
                "Import both poses before going live."), color = Rek.Amber, fontSize = 12.sp)
            if (!voiceAvailable) Text(t("Com áudio só do jogo, o avatar permanece em silêncio.",
                "With game-only audio, the avatar remains idle."), color = Rek.Amber, fontSize = 12.sp)
            LiveAvatarControls(config, canEdit, onConfig, t)
            Text(t("PNG com transparência, até 512 px por lado. Prévia manual; na live, reage à voz do mixer.",
                "Transparent PNG, up to 512 px per side. Manual preview; reacts to mixer voice during the live."),
                color = Rek.Sub, fontSize = 12.sp)
        }
    }
}

@Composable
internal fun LiveAvatarRuntimePanel(state: LiveStatus, t: (String, String) -> String) {
    if (state.avatarStatus == "off") return
    val context = LocalContext.current
    var draft by remember(state.avatarConfig) { mutableStateOf(state.avatarConfig) }
    fun command(name: String) {
        context.startService(Intent(context,RekLiveService::class.java)
            .setAction(RekLiveService.AVATAR).putExtra("command",name))
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Rek.CardHigh)
        .border(1.dp, Rek.Line, RoundedCornerShape(18.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (state.avatarConfig.tracking) "VTuber 2D Lite" else "PNGTuber", color = Rek.Text, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Text(when (state.avatarStatus) {
            "active" -> if (state.avatarTalking) t("Falando", "Talking") else t("Em silêncio", "Idle")
            "loading", "waiting" -> t("Carregando avatar…", "Loading avatar…")
            "hidden" -> t("Avatar oculto", "Avatar hidden")
            else -> t("Falha no avatar. A live continua.", "Avatar failed. Broadcast continues.")
        }, color = if (state.avatarStatus == "active" && state.avatarTalking) Rek.Green
            else if (state.avatarStatus == "error") Rek.Amber else Rek.Sub, fontSize = 13.sp)
        if (state.avatarConfig.tracking && state.avatarStatus == "active") {
            Text(when (state.avatarTracking) {
                "active" -> t("Rosto detectado · rastreamento local", "Face detected · local tracking")
                "searching" -> t("Procurando rosto…", "Looking for face…")
                else -> t("Rastreamento indisponível · avatar por voz", "Tracking unavailable · voice avatar")
            }, color = if (state.avatarTracking == "active") Rek.Green else Rek.Amber, fontSize = 12.sp)
            ActionButton(t("Recalibrar posição neutra", "Recalibrate neutral position"), Modifier.fillMaxWidth(),
                enabled = state.avatarTracking in listOf("active","searching")) { command("calibrate") }
        }
        val hidden = state.avatarStatus in listOf("hidden","error")
        ActionButton(if (hidden) t("Mostrar avatar", "Show avatar") else t("Ocultar avatar", "Hide avatar"),
            Modifier.fillMaxWidth()) { command(if (hidden) "show" else "hide") }
        if (state.audio == "device" || state.voiceMuted || state.muted)
            Text(t("Sem voz ativa: expressão em silêncio.", "Voice inactive: idle pose."), color = Rek.Sub, fontSize = 12.sp)
        else Meter(t("Nível da voz", "Voice level"), state.voicePeakDb, Rek.Green, null)
        LiveAvatarControls(draft,true,{ draft = it },t)
        ActionButton(t("Aplicar ajustes", "Apply settings"), Modifier.fillMaxWidth(),
            enabled = draft != state.avatarConfig) {
            val layout = draft.placement
            context.startService(Intent(context,RekLiveService::class.java)
                .setAction(RekLiveService.AVATAR).putExtra("command","apply")
                .putExtra("x",layout.x).putExtra("y",layout.y)
                .putExtra("size",layout.size).putExtra("opacity",layout.opacity)
                .putExtra("threshold",draft.thresholdDb).putExtra("hold",draft.holdMs)
                .putExtra("motionStrength",draft.motionStrength))
        }
    }
}

@Composable
private fun LiveAvatarControls(config: LiveAvatarConfig, enabled: Boolean,
    onConfig: (LiveAvatarConfig) -> Unit, t: (String, String) -> String) {
    val layout = config.placement
    if (config.tracking) Level(t("Intensidade do movimento", "Motion strength"),
        (config.motionStrength*100).toInt().toString() + "%", config.motionStrength,0f..1f,
        enabled = enabled) { onConfig(config.copy(motionStrength = it)) }
    Level(t("Sensibilidade (limiar)", "Sensitivity (threshold)"), config.thresholdDb.toInt().toString() + " dBFS",
        config.thresholdDb,-65f..-12f, enabled = enabled) { onConfig(config.copy(thresholdDb = it)) }
    Text(t("Valores mais negativos reagem a vozes mais baixas.", "More negative values react to quieter voices."),
        color = Rek.Sub, fontSize = 11.sp)
    Level(t("Tempo para fechar a boca", "Mouth close delay"), config.holdMs.toString() + " ms",
        config.holdMs.toFloat(),80f..600f,enabled = enabled) { onConfig(config.copy(holdMs = it.toInt())) }
    Level(t("Posição horizontal", "Horizontal position"), layout.x.toInt().toString() + "%", layout.x,0f..100f,
        enabled = enabled) { onConfig(config.copy(placement = layout.copy(x = it))) }
    Level(t("Posição vertical", "Vertical position"), layout.y.toInt().toString() + "%", layout.y,0f..100f,
        enabled = enabled) { onConfig(config.copy(placement = layout.copy(y = it))) }
    Level(t("Tamanho", "Size"), layout.size.toInt().toString() + "%", layout.size,10f..100f,
        enabled = enabled) { onConfig(config.copy(placement = layout.copy(size = it))) }
    Level(t("Opacidade", "Opacity"), layout.opacity.toInt().toString() + "%", layout.opacity,0f..100f,
        enabled = enabled) { onConfig(config.copy(placement = layout.copy(opacity = it))) }
}
