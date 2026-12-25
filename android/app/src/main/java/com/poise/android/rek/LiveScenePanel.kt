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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Menu
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.text.style.TextAlign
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
internal fun LiveScenePanel(status: LiveStatus, enabled: Boolean, t: (String, String) -> String,
    externalLayers: Set<LiveEditorSource>, sourceImporting: Boolean, initialPanel: String = "",
    onExit: () -> Unit, externalContent: @Composable (LiveEditorSource) -> Unit, onChatSetup: () -> Unit = {},onCaptureSetup:()->Unit={}) {
    var personalized by remember { mutableStateOf(true) }
    if (personalized) {
        StudioProjectEditor(status,enabled,t,onExit=onExit,onLegacy={personalized=false},externalLayers=externalLayers,sourceImporting=sourceImporting,externalContent=externalContent,onChatSetup=onChatSetup,initialPanel=initialPanel,onCaptureSetup=onCaptureSetup)
        return
    }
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
    var draft by remember { mutableStateOf(load(if (status.phase == "live") LiveSceneKind.from(status.scene) else LiveSceneKind.GAMEPLAY)) }
    var panel by remember { mutableStateOf(initialPanel) }
    var selected by remember { mutableStateOf(LiveEditorSource.SCREEN) }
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
    val navigationEnabled = !importing && !sourceImporting
    val layers = liveEditorLayers(draft, externalLayers)
    fun openSource(source: LiveEditorSource) {
        // Text/image/frame are authored by the real overlay renderer, not by a fake layer.
        if (source in listOf(LiveEditorSource.TEXT,LiveEditorSource.IMAGE,LiveEditorSource.FRAME) &&
            (draft.kind == LiveSceneKind.GAMEPLAY || source == LiveEditorSource.FRAME && draft.kind != LiveSceneKind.OVERLAY)) {
            draft = load(LiveSceneKind.OVERLAY)
        }
        selected = source
        panel = "properties"
    }
    var showProgram by remember { mutableStateOf(false) }
    val programVisible=showProgram&&status.phase=="live"
    val programFrame by StudioProgramPreview.state.collectAsState()
    DisposableEffect(programVisible) {
        if(programVisible) StudioProgramPreview.subscribe()
        onDispose { if(programVisible) StudioProgramPreview.unsubscribe() }
    }
    val previewContent: @Composable () -> Unit = {
        if(programVisible) Box(Modifier.fillMaxSize().background(Rek.Black),contentAlignment=Alignment.Center) {
            val frame=programFrame
            if(frame!=null) Image(frame.asImageBitmap(),contentDescription=t("Saída ao vivo","Live program"),modifier=Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
            else Text(t("Aguardando captura…","Waiting for capture…"),color=Rek.Sub,fontSize=12.sp)
        } else Column(Modifier.fillMaxSize().padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val ratio = previewW.toFloat() / previewH
                val canvasWidth = minOf(maxWidth, maxHeight * ratio)
                Box(Modifier.width(canvasWidth).aspectRatio(ratio).clip(RoundedCornerShape(4.dp))
                    .background(androidx.compose.ui.graphics.Color(0xFF151B29))
                    .border(1.dp, Rek.Line, RoundedCornerShape(4.dp)), contentAlignment = Alignment.Center) {
                    if (!draft.kind.coversScreen) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("▱", fontSize = 28.sp, color = Rek.Sub)
                        Text(t("Captura de tela", "Screen capture"), fontSize = 15.sp, color = Rek.Text)
                        Text(if (ratio >= 1f) t("Paisagem","Landscape") else t("Retrato","Portrait"), color = Rek.Sub, fontSize = 12.sp)
                    }
                    Image(preview, contentDescription = t("Prévia da arte da cena","Scene artwork preview"), modifier = Modifier.fillMaxSize())
                }
            }
            Text(t("Guia de enquadramento e arte · não é vídeo ao vivo","Framing and artwork guide · not live video"),
                color = Rek.Sub, fontSize = 11.sp, textAlign = TextAlign.Center)
        }
    }
    val panelContent: @Composable () -> Unit = {
        Column(Modifier.fillMaxSize().background(Rek.Black)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (panel == "properties") IconButton(onClick = { panel = "layers" }, enabled = navigationEnabled) {
                    Icon(Icons.Default.ArrowBack, contentDescription = t("Voltar às camadas","Back to layers"), tint = Rek.Sub)
                }
                Text(when (panel) {
                    "sources" -> t("Adicionar fonte","Add source")
                    "layers" -> t("Camadas","Layers")
                    "scenes" -> t("Minhas cenas","My scenes")
                    else -> selected.label(t)
                }, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = Rek.Text, modifier = Modifier.weight(1f))
                if (panel == "layers") IconButton(onClick = { panel = "sources" }, enabled = navigationEnabled) {
                    Icon(Icons.Default.Add, contentDescription = t("Adicionar fonte","Add source"), tint = Rek.Accent)
                }
                IconButton(onClick = { panel = "" }, enabled = navigationEnabled) {
                    Icon(Icons.Default.Close, contentDescription = t("Fechar painel","Close panel"), tint = Rek.Sub)
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Rek.Line))
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (panel) {
                    "sources" -> {
                        for (source in liveEditorCatalog) {
                            val added = source in layers
                            val canOpen = editorEnabled && navigationEnabled && (!source.external || !status.busy || added)
                            EditorSourceRow(source.label(t), if (added) "›" else "+", added, canOpen) { openSource(source) }
                        }
                        Text(t("Ative ou importe a fonte em suas propriedades. Câmera, avatar e Web precisam estar preparados antes de transmitir.",
                            "Enable or import the source in its properties. Camera, avatar and Web must be prepared before streaming."),
                            color = Rek.Sub, fontSize = 12.sp)
                    }
                    "layers" -> {
                        for (source in layers) {
                            EditorSourceRow(source.label(t), if (source == LiveEditorSource.SCREEN) t("Fixa","Locked") else "›",
                                selected == source, navigationEnabled) { openSource(source) }
                        }
                        Text(t("Toque em uma camada para editar. A ordem atual é a ordem real do compositor; reorganização livre ainda não disponível.",
                            "Tap a layer to edit. This is the real compositor order; free reordering is not available yet."), color = Rek.Sub, fontSize = 12.sp)
                    }
                    "scenes" -> {
                        for (kind in LiveSceneKind.values()) {
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(enabled = editorEnabled && navigationEnabled) {
                                draft = load(kind); selected = LiveEditorSource.SCREEN
                            }.padding(6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Box(Modifier.width(72.dp).aspectRatio(previewW.toFloat() / previewH).clip(RoundedCornerShape(5.dp))
                                    .background(androidx.compose.ui.graphics.Color(0xFF151B29))
                                    .border(1.dp, if (draft.kind == kind) Rek.Primary else Rek.Line, RoundedCornerShape(5.dp)), contentAlignment = Alignment.Center) {
                                    Text(if (kind.coversScreen) "▣" else "▱", color = Rek.Sub)
                                }
                                Text(kind.label(pt), color = if (draft.kind == kind) Rek.Accent else Rek.Text,
                                    fontWeight = if (draft.kind == kind) FontWeight.Bold else FontWeight.Normal,
                                    fontSize = 14.sp, modifier = Modifier.weight(1f))
                            }
                        }
                        ActionButton(t("Cenas personalizadas","Custom scenes"),Modifier.fillMaxWidth(),enabled=navigationEnabled) { personalized=true }
                        SectionTitle(t("Transição da cena","Scene transition"))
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
                    }
                    "properties" -> when (selected) {
                        LiveEditorSource.SCREEN -> Text(t("Fonte base fixa. A captura de tela fica atrás das demais fontes.","Fixed base source. Screen capture sits behind other sources."), color = Rek.Sub, fontSize = 13.sp)
                        LiveEditorSource.BACKGROUND -> Text(t("Fundo de tela cheia da cena predefinida.","Fullscreen background of the selected preset."), color = Rek.Sub, fontSize = 13.sp)
                        LiveEditorSource.TEXT -> {
                            OutlinedTextField(draft.title, { draft = draft.copy(title = it.take(48)) },
                                label = { Text(t("Título", "Title")) }, singleLine = true, enabled = enabled, modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(draft.subtitle, { draft = draft.copy(subtitle = it.take(80)) },
                                label = { Text(t("Subtítulo", "Subtitle")) }, singleLine = true, enabled = enabled, modifier = Modifier.fillMaxWidth())
                            SectionTitle(t("Cor do overlay", "Overlay color"))
                            Segmented(listOf("red" to t("Vermelho", "Red"), "white" to t("Branco", "White"),
                                "violet" to t("Roxo", "Violet"), "blue" to t("Azul", "Blue")), draft.accent, enabled) { draft = draft.copy(accent = it) }
                            if (draft.kind == LiveSceneKind.OVERLAY) {
                                Segmented(listOf(false to t("Inferior", "Bottom"), true to t("Superior", "Top")), draft.top, enabled) { draft = draft.copy(top = it) }
                            }
                        }
                        LiveEditorSource.FRAME -> {
                            Toggle(t("Moldura", "Frame"), null, draft.frame, editorEnabled) { draft = draft.copy(frame = it) }
                            Segmented(listOf("red" to t("Vermelho", "Red"), "white" to t("Branco", "White"),
                                "violet" to t("Roxo", "Violet"), "blue" to t("Azul", "Blue")), draft.accent, editorEnabled) { draft = draft.copy(accent = it) }
                        }
                        LiveEditorSource.IMAGE -> {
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
                        else -> externalContent(selected)
                    }
                }
            }
            if (panel == "scenes" || panel == "properties" && !selected.external) {
                Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                }
            }
        }
    }
    val railButtons: @Composable () -> Unit = {
        for ((id, icon, label) in listOf(
            Triple("sources", Icons.Default.Add, t("Fontes","Sources")),
            Triple("layers", Icons.Default.List, t("Camadas","Layers")),
            Triple("scenes", Icons.Default.Menu, t("Cenas","Scenes")))) {
            TextButton(onClick={panel=if(panel==id) "" else id;showProgram=false},enabled=navigationEnabled) {
                Column(horizontalAlignment=Alignment.CenterHorizontally) {
                    Icon(icon, contentDescription=label, tint=if(panel==id||panel=="properties"&&id=="layers")Rek.Accent else Rek.Text)
                    Text(label,color=Rek.Sub,fontSize=11.sp)
                }
            }
        }
    }
    Dialog(onDismissRequest = { if (navigationEnabled) onExit() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false, dismissOnBackPress = navigationEnabled)) {
        Column(Modifier.fillMaxSize().background(Rek.Black)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onExit, enabled = navigationEnabled) {
                    Icon(Icons.Default.ArrowBack, contentDescription = t("Voltar à live","Back to live"), tint = Rek.Text)
                }
                Column(Modifier.weight(1f)) {
                    Text(t("Editor de cenas","Scene editor"), color = Rek.Text, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text(draft.kind.label(pt) + " · " + if (previewW >= previewH) t("Paisagem","Landscape") else t("Retrato","Portrait"),
                        color = Rek.Sub, fontSize = 11.sp)
                }
                if(status.phase=="live") TextButton(onClick={showProgram=!showProgram;if(showProgram)panel=""},enabled=navigationEnabled) {Text(if(programVisible)t("Editar","Edit") else t("Ao vivo","Live"))}
                else TextButton(onClick = { panel = "scenes" }, enabled = navigationEnabled) { Text(t("Salvar","Save")) }
            }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).background(Rek.Card)) {
                if (maxWidth >= 600.dp && maxWidth > maxHeight) {
                    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.weight(1.3f).fillMaxHeight()) { previewContent() }
                        if (panel.isNotEmpty()) Box(Modifier.weight(1f).fillMaxHeight()) { panelContent() }
                        Column(Modifier.width(76.dp).fillMaxHeight().verticalScroll(rememberScrollState()),horizontalAlignment=Alignment.CenterHorizontally){railButtons()}
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxWidth().weight(if (panel.isEmpty()) 1f else .85f)) { previewContent() }
                        if(panel.isNotEmpty()) Box(Modifier.fillMaxWidth().weight(1.15f)){panelContent()}
                        Row(Modifier.fillMaxWidth().heightIn(min=56.dp).background(Rek.Black).horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){railButtons()}
                    }
                }
            }
            Text(t("Cenas alteram o vídeo, não o áudio. Não use como proteção de privacidade.",
                "Scenes change video, not audio. Do not use as privacy protection."), color = Rek.Sub, fontSize = 10.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp))
        }
    }
}

@Composable
private fun EditorSourceRow(title: String, trailing: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
        .background(if (selected) Rek.Primary.copy(alpha = .12f) else Rek.Card)
        .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 12.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, color = if (enabled) Rek.Text else Rek.Sub, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(trailing, color = if (selected) Rek.Accent else Rek.Sub, fontSize = 13.sp)
    }
}
