package com.poise.android.rek

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.ui.platform.LocalConfiguration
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
            prefs.getString(prefix + "_accent", "red") ?: "red",
            prefs.getBoolean(prefix + "_image", false), prefs.getFloat(prefix + "_imageX", 50f),
            prefs.getFloat(prefix + "_imageY", 50f), prefs.getFloat(prefix + "_imageSize", 40f),
            prefs.getFloat(prefix + "_imageOpacity", 100f)).sanitized()
    }
    fun save(spec: LiveSceneSpec) {
        val scene = spec.sanitized()
        val prefix = scene.kind.name
        prefs.edit().putString(prefix + "_title", scene.title).putString(prefix + "_subtitle", scene.subtitle)
            .putBoolean(prefix + "_top", scene.top).putBoolean(prefix + "_frame", scene.frame)
            .putString(prefix + "_accent", scene.accent).putBoolean(prefix + "_image", scene.imageEnabled)
            .putFloat(prefix + "_imageX", scene.imageX).putFloat(prefix + "_imageY", scene.imageY)
            .putFloat(prefix + "_imageSize", scene.imageSize).putFloat(prefix + "_imageOpacity", scene.imageOpacity).apply()
    }
    var draft by remember { mutableStateOf(load(LiveSceneKind.GAMEPLAY)) }
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    var importKind by remember { mutableStateOf<LiveSceneKind?>(null) }
    var imageRevision by remember { mutableIntStateOf(0) }
    var importFailed by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val kind = importKind
        if (uri == null || kind == null) {
            importing = false
            importKind = null
        } else scope.launch {
            try {
                withContext(Dispatchers.IO) { LiveSceneAssets.importImage(context.applicationContext, kind, uri) }
                if (draft.kind == kind) draft = draft.copy(imageEnabled = true)
                imageRevision++
                importFailed = false
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { importFailed = true }
            finally { importing = false; importKind = null }
        }
    }
    val assetKey = draft.kind to imageRevision
    val loaded by produceState<Pair<Pair<LiveSceneKind, Int>, Bitmap?>?>(null, assetKey) {
        value = null
        val image = withContext(Dispatchers.IO) { LiveSceneAssets.load(context.applicationContext, assetKey.first) }
        value = assetKey to image
    }
    val artwork = loaded?.takeIf { it.first == assetKey }?.second
    var stingerRevision by remember { mutableIntStateOf(0) }
    val stingerPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val kind = importKind
        if (uri == null || kind == null) { importing = false; importKind = null }
        else scope.launch {
            try {
                withContext(Dispatchers.IO) { LiveStingerAssets.importVideo(context.applicationContext,kind,uri) }
                stingerRevision++
                importFailed = false
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { importFailed = true }
            finally { importing = false; importKind = null }
        }
    }
    val editorEnabled = enabled && !importing
    var transition by remember(draft.kind) {
        mutableStateOf(LiveTransition.from(prefs.getString(draft.kind.name + "_transition", "CUT")))
    }
    var duration by remember(draft.kind) {
        mutableIntStateOf(prefs.getInt(draft.kind.name + "_duration", 400).coerceIn(200, 1500))
    }
    val stingerReady = remember(draft.kind,stingerRevision) { LiveStingerAssets.exists(context,draft.kind) }
    val transitionReady = transition != LiveTransition.STINGER || stingerReady
    fun saveTransition() {
        prefs.edit().putString(draft.kind.name + "_transition", transition.name)
            .putInt(draft.kind.name + "_duration", duration).apply()
    }
    val (previewW, previewH) = LiveSceneRenderer.textureSize(
        status.sceneWidth.takeIf { it > 0 } ?: 1280, status.sceneHeight.takeIf { it > 0 } ?: 720)
    val preview = remember(draft, previewW, previewH, artwork) {
        // Small editor-only preview, never a screenshot of the user.
        val (w, h) = LiveSceneRenderer.textureSize(previewW / 2, previewH / 2)
        LiveSceneRenderer.render(draft, w, h, artwork).asImageBitmap()
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Rek.CardHigh)
        .border(1.dp, Rek.Line, RoundedCornerShape(18.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t("Cenas", "Scenes"), color = Rek.Text, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f))
            if (status.phase == "live") Badge(t("Cena: ", "Scene: ") + LiveSceneKind.from(status.scene).label(pt), Rek.Accent)
        }
        val previewContent: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.fillMaxWidth().aspectRatio(previewW.toFloat() / previewH).clip(RoundedCornerShape(12.dp))
                    .background(Rek.Black).border(1.dp, Rek.Line, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                    if (!draft.kind.coversScreen) Text(t("ÁREA DO GAMEPLAY", "GAMEPLAY AREA"), fontSize = 11.sp, color = Rek.Sub)
                    Image(preview, contentDescription = t("Prévia da composição", "Composition preview"), modifier = Modifier.fillMaxSize())
                }
                Text(t("Prévia da arte, não do vídeo real.", "Artwork preview, not actual video."), fontSize = 11.sp, color = Rek.Sub)
            }
        }
        val scenePicker: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                SectionTitle(t("Suas cenas","Your scenes"))
                for (pair in LiveSceneKind.values().toList().chunked(2)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (kind in pair) ActionButton(kind.label(pt), Modifier.weight(1f), primary = draft.kind == kind,
                            enabled = editorEnabled) { draft = load(kind) }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        if (LocalConfiguration.current.screenWidthDp >= 600) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(Modifier.weight(1.4f)) { previewContent() }
                Column(Modifier.weight(1f)) { scenePicker() }
            }
        } else {
            previewContent()
            scenePicker()
        }
        SectionTitle(t("Editar cena selecionada","Edit selected scene"))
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
        if (draft.kind != LiveSceneKind.GAMEPLAY) {
            SectionTitle(t("Imagem personalizada", "Custom image"))
            ActionButton(if (importing) t("Importando…", "Importing…") else if (artwork == null)
                t("Importar PNG / JPG / WebP", "Import PNG / JPG / WebP") else t("Substituir imagem", "Replace image"),
                Modifier.fillMaxWidth(), enabled = editorEnabled && !status.busy) {
                importing = true
                importKind = draft.kind
                importFailed = false
                picker.launch("image/*")
            }
            if (status.busy) Text(t("Importe suas imagens antes de iniciar a live. Ajuste as já importadas aqui.",
                "Import images before going live. Adjust previously imported images here."), color = Rek.Sub, fontSize = 12.sp)
            if (importFailed) Text(t("Não foi possível importar. Use PNG, JPG ou WebP estático até 16 MB.",
                "Unable to import. Use a static PNG, JPG or WebP up to 16 MB."), color = Rek.Amber, fontSize = 12.sp)
            if (artwork != null || draft.imageEnabled) {
                Toggle(t("Mostrar imagem", "Show image"), null, draft.imageEnabled, editorEnabled) {
                    draft = draft.copy(imageEnabled = it)
                }
                if (draft.imageEnabled && artwork != null) {
                    Level(t("Tamanho", "Size"), draft.imageSize.toInt().toString() + "%", draft.imageSize, 5f..100f,
                        enabled = editorEnabled) { draft = draft.copy(imageSize = it) }
                    Level(t("Posição horizontal", "Horizontal position"), draft.imageX.toInt().toString() + "%", draft.imageX, 0f..100f,
                        enabled = editorEnabled) { draft = draft.copy(imageX = it) }
                    Level(t("Posição vertical", "Vertical position"), draft.imageY.toInt().toString() + "%", draft.imageY, 0f..100f,
                        enabled = editorEnabled) { draft = draft.copy(imageY = it) }
                    Level(t("Opacidade", "Opacity"), draft.imageOpacity.toInt().toString() + "%", draft.imageOpacity, 0f..100f,
                        enabled = editorEnabled) { draft = draft.copy(imageOpacity = it) }
                }
            }
            if (artwork == null && draft.imageEnabled && !importing) Text(t("Carregando imagem ou arquivo indisponível.",
                "Loading image or file unavailable."), color = Rek.Sub, fontSize = 12.sp)
        }
        SectionTitle(t("Transição", "Transition"))
        SelectBox(LiveTransition.values().map { it to it.label(pt) }, transition, enabled) { transition = it }
        if (transition == LiveTransition.STINGER) {
            Text(if (stingerReady) t("Clipe importado para esta cena.","Clip imported for this scene.")
                else t("Importe um vídeo de 0,3 a 3 segundos antes da live.","Import a 0.3–3 second video before going live."),
                color = if (stingerReady) Rek.Green else Rek.Sub,fontSize = 12.sp)
            ActionButton(if (importing) t("Importando…","Importing…") else t("Importar vídeo Stinger","Import stinger video"),
                Modifier.fillMaxWidth(),enabled = editorEnabled && !status.busy) {
                importKind = draft.kind; importing = true; importFailed = false
                stingerPicker.launch("video/*")
            }
            if (stingerReady && !status.busy) ActionButton(t("Remover Stinger","Remove stinger"),Modifier.fillMaxWidth(),
                enabled = editorEnabled) { LiveStingerAssets.remove(context,draft.kind); stingerRevision++ }
            if (importFailed) Text(t("Não foi possível importar o vídeo. Use MP4/WebM compatível, até 20 MB.",
                "Could not import video. Use a compatible MP4/WebM, up to 20 MB."),color = Rek.Amber,fontSize = 12.sp)
            Text(t("Stinger de tela cheia, sem áudio ou transparência; duração original. Prepare-o antes da live.",
                "Fullscreen stinger, no audio or transparency; original duration. Prepare before going live."),
                color = Rek.Sub,fontSize = 12.sp)
        } else if (transition != LiveTransition.CUT) {
            Level(t("Duração", "Duration"), duration.toString() + " ms", duration.toFloat(), 200f..1500f,
                enabled = enabled, steps = 12) { duration = it.toInt() }
        }
        var saved by remember(draft, transition, duration) { mutableStateOf(false) }
        ActionButton(if (saved) t("Cena salva", "Scene saved") else t("Salvar cena", "Save scene"),
            Modifier.fillMaxWidth(), enabled = editorEnabled && transitionReady && (!draft.imageEnabled || artwork != null)) { save(draft); saveTransition(); saved = true }
        if (status.phase == "live") {
            ActionButton(if (status.scenePending) t("Aplicando…", "Applying…") else t("Aplicar na transmissão", "Apply to broadcast"),
                Modifier.fillMaxWidth(), primary = true, enabled = editorEnabled && transitionReady && !status.scenePending && (!draft.imageEnabled || artwork != null)) {
                val scene = draft.sanitized()
                save(scene)
                saveTransition()
                context.startService(Intent(context, RekLiveService::class.java).setAction(RekLiveService.SCENE)
                    .putExtra("scene", scene.kind.name).putExtra("sceneTitle", scene.title)
                    .putExtra("sceneSubtitle", scene.subtitle).putExtra("sceneTop", scene.top)
                    .putExtra("sceneFrame", scene.frame).putExtra("sceneAccent", scene.accent)
                    .putExtra("sceneTransition", transition.name).putExtra("sceneDuration", duration)
                    .putExtra("sceneImage", scene.imageEnabled).putExtra("sceneImageX", scene.imageX)
                    .putExtra("sceneImageY", scene.imageY).putExtra("sceneImageSize", scene.imageSize)
                    .putExtra("sceneImageOpacity", scene.imageOpacity))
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
