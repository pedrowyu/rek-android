package com.poise.android.rek

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun LiveScenePanel(status: LiveStatus, enabled: Boolean, t: (String, String) -> String) {
    val context = LocalContext.current
    val pt = t("pt", "en") == "pt"
    val prefs = remember(context) { context.getSharedPreferences("rek_live_scenes", 0) }
    fun load(kind: LiveSceneKind): LiveSceneSpec {
        val prefix = kind.name
        return LiveSceneSpec(kind, prefs.getString(prefix + "_title", kind.defaultTitle(pt)).orEmpty(),
            prefs.getString(prefix + "_subtitle", kind.defaultSubtitle(pt)).orEmpty(),
            prefs.getBoolean(prefix + "_top", false), prefs.getBoolean(prefix + "_frame", kind == LiveSceneKind.OVERLAY),
            prefs.getString(prefix + "_accent", "red") ?: "red").sanitized()
    }
    fun save(spec: LiveSceneSpec) {
        val scene = spec.sanitized()
        val prefix = scene.kind.name
        prefs.edit().putString(prefix + "_title", scene.title).putString(prefix + "_subtitle", scene.subtitle)
            .putBoolean(prefix + "_top", scene.top).putBoolean(prefix + "_frame", scene.frame)
            .putString(prefix + "_accent", scene.accent).apply()
    }
    var draft by remember { mutableStateOf(load(LiveSceneKind.GAMEPLAY)) }
    var transition by remember(draft.kind) {
        mutableStateOf(LiveTransition.from(prefs.getString(draft.kind.name + "_transition", "CUT")))
    }
    var duration by remember(draft.kind) {
        mutableIntStateOf(prefs.getInt(draft.kind.name + "_duration", 400).coerceIn(200, 1500))
    }
    fun saveTransition() {
        prefs.edit().putString(draft.kind.name + "_transition", transition.name)
            .putInt(draft.kind.name + "_duration", duration).apply()
    }
    val (previewW, previewH) = LiveSceneRenderer.textureSize(
        status.sceneWidth.takeIf { it > 0 } ?: 1280, status.sceneHeight.takeIf { it > 0 } ?: 720)
    val preview = remember(draft, previewW, previewH) {
        // Small editor-only preview, never a screenshot of the user.
        val (w, h) = LiveSceneRenderer.textureSize(previewW / 2, previewH / 2)
        LiveSceneRenderer.render(draft, w, h).asImageBitmap()
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Rek.CardHigh)
        .border(1.dp, Rek.Line, RoundedCornerShape(18.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t("Cenas", "Scenes"), color = Rek.Text, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f))
            if (status.phase == "live") Badge(t("Cena: ", "Scene: ") + LiveSceneKind.from(status.scene).label(pt), Rek.Accent)
        }
        Box(Modifier.fillMaxWidth().aspectRatio(previewW.toFloat() / previewH).clip(RoundedCornerShape(12.dp))
            .background(Rek.Black).border(1.dp, Rek.Line, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            if (!draft.kind.coversScreen) Text(t("ÁREA DO GAMEPLAY", "GAMEPLAY AREA"), fontSize = 11.sp, color = Rek.Sub)
            Image(preview, contentDescription = t("Prévia da composição", "Composition preview"), modifier = Modifier.fillMaxSize())
        }
        Text(t("Prévia da arte, não do vídeo real.", "Artwork preview, not actual video."), fontSize = 11.sp, color = Rek.Sub)
        SelectBox(LiveSceneKind.values().map { it to it.label(pt) }, draft.kind, enabled) { kind -> draft = load(kind) }
        if (draft.kind != LiveSceneKind.GAMEPLAY) {
            OutlinedTextField(draft.title, { draft = draft.copy(title = it.take(48)) },
                label = { Text(t("Título", "Title")) }, singleLine = true, enabled = enabled, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(draft.subtitle, { draft = draft.copy(subtitle = it.take(80)) },
                label = { Text(t("Subtítulo", "Subtitle")) }, singleLine = true, enabled = enabled, modifier = Modifier.fillMaxWidth())
            SectionTitle(t("Cor do overlay", "Overlay color"))
            Segmented(listOf("red" to t("Vermelho", "Red"), "white" to t("Branco", "White"),
                "violet" to t("Roxo", "Violet"), "blue" to t("Azul", "Blue")), draft.accent, enabled) { draft = draft.copy(accent = it) }
            if (draft.kind == LiveSceneKind.OVERLAY) {
                Segmented(listOf(false to t("Inferior", "Bottom"), true to t("Superior", "Top")), draft.top, enabled) { draft = draft.copy(top = it) }
                Toggle(t("Moldura", "Frame"), null, draft.frame, enabled) { draft = draft.copy(frame = it) }
            }
        }
        SectionTitle(t("Transição", "Transition"))
        SelectBox(LiveTransition.values().map { it to it.label(pt) }, transition, enabled) { transition = it }
        if (transition != LiveTransition.CUT) {
            Level(t("Duração", "Duration"), duration.toString() + " ms", duration.toFloat(), 200f..1500f,
                enabled = enabled, steps = 12) { duration = it.toInt() }
        }
        var saved by remember(draft, transition, duration) { mutableStateOf(false) }
        ActionButton(if (saved) t("Cena salva", "Scene saved") else t("Salvar cena", "Save scene"),
            Modifier.fillMaxWidth(), enabled = enabled) { save(draft); saveTransition(); saved = true }
        if (status.phase == "live") {
            ActionButton(if (status.scenePending) t("Aplicando…", "Applying…") else t("Aplicar na transmissão", "Apply to broadcast"),
                Modifier.fillMaxWidth(), primary = true, enabled = enabled && !status.scenePending) {
                val scene = draft.sanitized()
                save(scene)
                saveTransition()
                context.startService(Intent(context, RekLiveService::class.java).setAction(RekLiveService.SCENE)
                    .putExtra("scene", scene.kind.name).putExtra("sceneTitle", scene.title)
                    .putExtra("sceneSubtitle", scene.subtitle).putExtra("sceneTop", scene.top)
                    .putExtra("sceneFrame", scene.frame).putExtra("sceneAccent", scene.accent)
                    .putExtra("sceneTransition", transition.name).putExtra("sceneDuration", duration))
            }
            if (status.sceneIssue) Text(t("Não foi possível aplicar a cena. Tente novamente.", "Could not apply scene. Try again."),
                color = Rek.Amber, fontSize = 12.sp)
        } else {
            Text(t("A live começa em Gameplay. Selecione uma cena durante a transmissão.", "The live starts in Gameplay. Select a scene while broadcasting."),
                fontSize = 12.sp, color = Rek.Sub)
        }
        Text(t("As cenas alteram o vídeo, não desligam o áudio. Não use como proteção de privacidade: a captura e a troca de cena têm latência.",
            "Scenes change video, not audio. Do not use as privacy protection: capture and scene changes have latency."),
            color = Rek.Sub, fontSize = 12.sp)
    }
}
