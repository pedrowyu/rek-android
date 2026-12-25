package com.poise.android.rek

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun StudioProjectEditor(status: LiveStatus, enabled: Boolean, t: (String,String) -> String,
    onExit: () -> Unit, onLegacy: () -> Unit, externalLayers: Set<LiveEditorSource> = emptySet(),
    sourceImporting: Boolean = false, externalContent: @Composable (LiveEditorSource)->Unit = {},onChatSetup: ()->Unit = {},initialPanel:String="",onCaptureSetup:()->Unit={}) {
    val context = LocalContext.current
    val initial = remember { runCatching { StudioProjects.load(context) } }
    var scenes by remember { mutableStateOf(initial.getOrDefault(emptyList())) }
    var sceneId by remember { mutableStateOf(status.studioSceneId?.takeIf { id->scenes.any{it.id==id} } ?: scenes.firstOrNull()?.id) }
    var selected by remember { mutableStateOf<String?>(null) }
    var panel by remember { mutableStateOf(if (scenes.isEmpty()) "scenes" else initialPanel.takeIf{it in setOf("sources","layers","scenes")}.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var pendingScene by remember { mutableStateOf<String?>(null) }
    var deleteScene by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val scene = scenes.firstOrNull { it.id == sceneId }
    val studioTransition=scene?.transition ?: LiveTransition.CUT
    val studioDuration=(scene?.transitionDuration ?: 400).toFloat()
    val layer = scene?.layers?.firstOrNull { it.id == selected }
    var stingerRevision by remember { mutableIntStateOf(0) }
    var webRevision by remember { mutableIntStateOf(0) }
    val stingerReady=remember(sceneId,stingerRevision){sceneId?.let{LiveStingerAssets.studioExists(context,it)}?:false}
    val transitionReady=studioTransition!=LiveTransition.STINGER||stingerReady
    val navigationEnabled = !importing && !sourceImporting
    val editable = enabled && initial.isSuccess && navigationEnabled
    fun ensureScene(): String {
        sceneId?.takeIf { id -> scenes.any { it.id == id } }?.let { return it }
        val new = StudioScene(name=t("Minha cena","My scene") + " " + (scenes.size+1))
        scenes = scenes+new
        sceneId = new.id
        return new.id
    }
    fun changeScene(id: String?, update: (StudioScene)->StudioScene) {
        scenes = scenes.map { if(it.id == id) update(it) else it }
    }
    fun changeLayer(update: (StudioLayer)->StudioLayer) {
        val id = selected ?: return
        changeScene(sceneId) { it.update(id,update) }
    }
    fun persist(): Boolean {
        if (initial.isFailure) return false
        return try { StudioProjects.save(context,scenes); error=null; true }
        catch (_: Exception) { error=t("Não foi possível salvar as cenas.","Could not save scenes."); false }
    }
    fun add(source: StudioSource) {
        val id = ensureScene()
        val l = when(source) {
            StudioSource.TEXT -> StudioLayer(source=source,name=t("Texto","Text"),value=t("Seu texto","Your text"))
            StudioSource.QR -> StudioLayer(source=source,name=t("Código QR","QR code"),rect=StudioRect(.65f,.55f,.3f,.4f))
            StudioSource.MEDIA, StudioSource.AVATAR3D -> return
            StudioSource.CHAT -> StudioLayer(source=source,name="Chat",rect=StudioRect(.65f,.10f,.33f,.7f))
            StudioSource.FRAME -> StudioLayer(source=source,name=source.label(t),value="#D32F42",rect=StudioRect(0f,0f,1f,1f))
            StudioSource.BACKGROUND -> StudioLayer(source=source,name=source.label(t),value="#101012",rect=StudioRect(0f,0f,1f,1f))
            else -> StudioLayer(source=source,name=source.label(t),rect=StudioRect(.68f,.60f,.3f,.38f))
        }
        changeScene(id) { it.copy(layers=it.layers+l,unified=it.unified || source.externalKind!=null) }
        selected=l.id; panel="properties"
    }
    var pickingModel by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val isModel = pickingModel
        pickingModel = false
        val target = pendingScene
        if (uri == null || target == null) { importing=false; pendingScene=null }
        else scope.launch {
            try {
                val imported = withContext(Dispatchers.IO) { if(isModel) StudioModelImport.import(context.applicationContext,uri) else StudioMediaImport.import(context.applicationContext,uri) }
                changeScene(target) { it.copy(layers=it.layers+imported) }
                selected=imported.id; panel="properties"; error=null
            } catch(e: CancellationException) { throw e }
            catch (_: Exception) { error=if(isModel) t("Modelo incompatível. Use GLB, VRM ou glTF 2.0 autocontido, até 48 MB.","Unsupported model. Use a self-contained GLB, VRM or glTF 2.0 file, up to 48 MB.") else t("Mídia incompatível ou muito grande. Use foto, GIF ou vídeo local.","Unsupported or oversized media. Choose a local photo, GIF or video.") }
            finally { importing=false; pendingScene=null }
        }
    }
    val stingerPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target=pendingScene
        if(uri==null||target==null){importing=false;pendingScene=null}
        else scope.launch {
            try {
                withContext(Dispatchers.IO){LiveStingerAssets.importStudioVideo(context.applicationContext,target,uri)}
                stingerRevision++;error=null
            } catch(e:CancellationException){throw e}
            catch(_:Exception){error=t("Stinger incompatível. Use vídeo de 0,3 a 3 segundos e até 20 MB.","Unsupported stinger. Use a 0.3 to 3 second video up to 20 MB.")}
            finally{importing=false;pendingScene=null}
        }
    }
    val rawW = status.sceneWidth.takeIf { it > 0 } ?: 1280
    val rawH = status.sceneHeight.takeIf { it > 0 } ?: 720
    val ratio = rawW.toFloat()/rawH
    val (w,h) = LiveSceneRenderer.textureSize(rawW,rawH).let { (a,b) -> (a*2/3).coerceAtLeast(2) to (b*2/3).coerceAtLeast(2) }
    // Program is the applied scene, not the editable draft. Keep the two modes distinct.
    var showProgram by remember { mutableStateOf(false) }
    val programFrame by StudioProgramPreview.state.collectAsState()
    val programVisible = showProgram && status.phase == "live"
    DisposableEffect(programVisible) {
        if(programVisible) StudioProgramPreview.subscribe()
        onDispose { if(programVisible) StudioProgramPreview.unsubscribe() }
    }
    val preview by produceState<Bitmap?>(null,scene,w,h,programVisible) {
        value=null
        if(scene != null&&!programVisible) {
            try {
                if(scene.layers.any { it.source==StudioSource.AVATAR3D }) delay(200)
                withContext(Dispatchers.IO) {
                    StudioMediaRenderer(context.applicationContext,scene,RekLiveService::drawStudioSource,preview=true).use { renderer ->
                        val start=SystemClock.elapsedRealtime()
                        do {
                            val frame=renderer.render(w,h,SystemClock.elapsedRealtime()-start)
                            withContext(Dispatchers.Main.immediate) { value=frame }
                            if (!renderer.animated) break
                            delay(125)
                        } while(isActive)
                    }
                }
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { value=null; error=t("Não foi possível renderizar a prévia desta cena.","Could not render this scene preview.") }
            catch(_: LinkageError) { value=null; error=t("Motor gráfico 3D indisponível neste aparelho.","3D graphics engine unavailable on this device.") }
        }
    }
    val currentScene by rememberUpdatedState(scene)
    val currentLayer by rememberUpdatedState(layer)
    val currentEditable by rememberUpdatedState(editable)
    val onTransform by rememberUpdatedState<(Float,Float,Float)->Unit>({dx,dy,zoom ->
        if (currentEditable) changeLayer { if(it.locked) it else it.copy(rect=it.rect.transform(dx,dy,zoom)) }
    })
    val previewPane: @Composable ()->Unit = {
        if(programVisible) {
            Box(Modifier.fillMaxSize().background(Rek.Black),contentAlignment=Alignment.Center) {
                val frame=programFrame
                if(frame!=null) Image(frame.asImageBitmap(),contentDescription=t("Saída ao vivo","Live program"),modifier=Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                else Text(t("Aguardando captura…","Waiting for capture…"),color=Rek.Sub,fontSize=12.sp)
            }
        } else {
        BoxWithConstraints(Modifier.fillMaxSize().padding(8.dp),contentAlignment=Alignment.Center) {
            val cw=minOf(maxWidth,maxHeight*ratio)
            Box(Modifier.width(cw).aspectRatio(ratio).background(Color(0xFF151B29))
                .pointerInput(sceneId) {
                    detectTapGestures { pos ->
                        selected=currentScene?.hit(pos.x/size.width.coerceAtLeast(1),pos.y/size.height.coerceAtLeast(1))?.id
                    }
                }.pointerInput(sceneId) {
                    detectTransformGestures { _,pan,zoom,_ ->
                        if(currentLayer!=null && currentEditable) onTransform(pan.x/size.width.coerceAtLeast(1),pan.y/size.height.coerceAtLeast(1),zoom)
                    }
                },contentAlignment=Alignment.Center) {
                Text(t("Captura de tela","Screen capture"),color=Rek.Sub,fontSize=12.sp)
                preview?.let { Image(it.asImageBitmap(),contentDescription=t("Prévia da composição","Composition preview"),modifier=Modifier.fillMaxSize()) }
                if(layer!=null) Canvas(Modifier.fillMaxSize()) {
                    val r=layer.rect
                    drawRect(if(layer.locked) Color.Gray else Color(0xFFFF5260),Offset(r.x*size.width,r.y*size.height),
                        Size(r.w*size.width,r.h*size.height),style=Stroke(width=2.dp.toPx()))
                }
            }
        }
    }
    }
    val panelPane: @Composable ()->Unit = {
        Column(Modifier.fillMaxSize().background(Rek.Black)) {
            Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
                Text(when(panel) {
                    "sources" -> t("Adicionar fonte","Add source")
                    "layers" -> t("Camadas","Layers")
                    "scenes" -> t("Minhas cenas","My scenes")
                    else -> layer?.name ?: t("Propriedades","Properties")
                },fontWeight=FontWeight.Bold,color=Rek.Text,fontSize=17.sp,modifier=Modifier.weight(1f))
                TextButton(onClick={panel=""},enabled=navigationEnabled) { Text("×") }
            }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(10.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                when(panel) {
                    "scenes" -> {
                        ActionButton(t("+ Nova cena","+ New scene"),Modifier.fillMaxWidth(),enabled=editable) {
                            val new=StudioScene(name=t("Minha cena","My scene")+" "+(scenes.size+1))
                            scenes=scenes+new; sceneId=new.id; selected=null
                        }
                        for(item in scenes) {
                            key(item.id) {
                                ActionButton(item.name,Modifier.fillMaxWidth(),primary=item.id==sceneId,enabled=navigationEnabled) { sceneId=item.id; selected=null }
                            }
                        }
                        if(scene!=null) {
                            OutlinedTextField(scene.name,{v -> changeScene(scene.id){it.copy(name=v.take(80))}},label={Text(t("Nome da cena","Scene name"))},enabled=editable,singleLine=true,modifier=Modifier.fillMaxWidth())
                            SectionTitle(t("Transição ao aplicar","Transition on apply"))
                            SelectBox(LiveTransition.values().map { it to if(it==LiveTransition.CUT)t("Corte","Cut") else it.name.replace('_',' ') },studioTransition,editable&&!status.scenePending){value->changeScene(scene.id){it.copy(transition=value)}}
                            if(studioTransition==LiveTransition.STINGER){
                                Text(if(stingerReady)t("Stinger pronto","Stinger ready") else t("Importe um vídeo Stinger","Import a stinger video"),color=Rek.Sub,fontSize=12.sp)
                                ActionButton(t("Importar vídeo Stinger","Import stinger video"),Modifier.fillMaxWidth(),enabled=editable&&!status.scenePending){
                                    pendingScene=scene.id;importing=true
                                    try{stingerPicker.launch(arrayOf("video/*"))}catch(_:Exception){importing=false;pendingScene=null}
                                }
                                if(stingerReady)ActionButton(t("Remover Stinger","Remove stinger"),Modifier.fillMaxWidth(),enabled=editable&&!status.scenePending){
                                    LiveStingerAssets.studioRemove(context,scene.id);stingerRevision++;changeScene(scene.id){it.copy(transition=LiveTransition.CUT)}
                                }
                                Text(t("Vídeo de tela cheia, sem áudio ou transparência, 0,3–3 s e até 20 MB.","Full-screen video, no audio or transparency, 0.3–3 s and up to 20 MB."),color=Rek.Sub,fontSize=12.sp)
                            }else if(studioTransition!=LiveTransition.CUT)Level(t("Duração","Duration"),"${studioDuration.toInt()} ms",studioDuration,200f..1200f,enabled=editable&&!status.scenePending){value->changeScene(scene.id){it.copy(transitionDuration=value.toInt())}}
                            ActionButton(t("Duplicar cena","Duplicate scene"),Modifier.fillMaxWidth(),enabled=editable) {
                                val duplicate=scene.duplicate().copy(name=scene.name+" "+t("(cópia)","(copy)"))
                                scenes=scenes+duplicate; sceneId=duplicate.id; selected=null
                            }
                            ActionButton(t("Excluir cena","Delete scene"),Modifier.fillMaxWidth(),enabled=editable) { deleteScene=scene.id }
                        }
                        ActionButton(t("Cenas predefinidas e outras fontes","Presets and other sources"),Modifier.fillMaxWidth(),enabled=navigationEnabled) {
                            if (initial.isFailure || persist()) onLegacy()
                        }
                    }
                    "sources" -> {
                        ActionButton(t("+ Mídias · fotos, GIFs, vídeos","+ Media · photos, GIFs, videos"),Modifier.fillMaxWidth(),enabled=editable) {
                            pendingScene=ensureScene(); importing=true
                            try { picker.launch(arrayOf("image/*","video/*")) } catch(_:Exception){ importing=false; pendingScene=null }
                        }
                        ActionButton(t("+ Texto","+ Text"),Modifier.fillMaxWidth(),enabled=editable) { add(StudioSource.TEXT) }
                        if(!status.offline) ActionButton("+ Chat",Modifier.fillMaxWidth(),enabled=editable) { add(StudioSource.CHAT) }
                        ActionButton(t("+ Código QR","+ QR code"),Modifier.fillMaxWidth(),enabled=editable) { add(StudioSource.QR) }
                        ActionButton(t("+ Avatar 3D · VRM / GLB / glTF","+ 3D avatar · VRM / GLB / glTF"),Modifier.fillMaxWidth(),enabled=editable) {
                            pendingScene=ensureScene(); importing=true; pickingModel=true
                            try { picker.launch(arrayOf("*/*")) } catch(_:Exception){ importing=false; pendingScene=null; pickingModel=false }
                        }
                        Text(t("GIFs e vídeos em loop. Vídeos com áudio usam o mixer quando a cena é aplicada. A importação depende do codec do aparelho.","GIFs and videos loop. Video audio enters the mixer when the scene is applied. Import depends on device codec support."),color=Rek.Sub,fontSize=12.sp)
                        for(source in listOf(StudioSource.CAMERA,StudioSource.AVATAR2D,StudioSource.WEB,StudioSource.REMOTE,StudioSource.FRAME,StudioSource.BACKGROUND)) {
                            if (status.offline && source==StudioSource.REMOTE) continue
                            ActionButton("+ "+source.label(t),Modifier.fillMaxWidth(),enabled=editable) { add(source) }
                        }
                        Text(t("Cada camada externa usa a fonte de sessão configurada. Duplicatas compartilham o mesmo sinal; a posição e a opacidade são individuais.",
                            "Each external layer uses its configured session source. Duplicates share the feed, with individual position and opacity."),color=Rek.Sub,fontSize=12.sp)
                        ActionButton(t("Configurações legadas e cenas predefinidas","Legacy setup and presets"),Modifier.fillMaxWidth(),enabled=navigationEnabled) { if(persist()) onLegacy() }
                    }
                    "layers" -> {
                        ActionButton(t("+ Adicionar fonte","+ Add source"),Modifier.fillMaxWidth(),enabled=editable) { panel="sources" }
                        for(item in scene?.layers.orEmpty().asReversed()) {
                            key(item.id) {
                                Row(Modifier.fillMaxWidth().background(if(selected==item.id) Rek.Primary.copy(alpha=.14f) else Rek.Card)
                                    .clickable { selected=item.id;panel="properties" }.padding(9.dp),verticalAlignment=Alignment.CenterVertically) {
                                    Text(item.name+(if(!item.visible) " · "+t("Oculta","Hidden") else ""),modifier=Modifier.weight(1f),color=Rek.Text,fontSize=14.sp)
                                    if(item.locked) Text(t("Fixa","Locked"),color=Rek.Sub,fontSize=11.sp)
                                    else Text("›",color=Rek.Accent)
                                }
                            }
                        }
                        if (scene?.unified == false) {
                            Text(t("Cena antiga: fontes externas globais ainda aparecem acima da composição.","Legacy scene: global sources still appear above the composition."),color=Rek.Sub,fontSize=12.sp)
                            ActionButton(t("Converter para camadas unificadas","Convert to unified layers"),Modifier.fillMaxWidth(),enabled=editable) {
                                changeScene(sceneId) { current ->
                                    val added=StudioSource.values().filter { it.externalKind in externalLayers && (status.offline.not() || it!=StudioSource.REMOTE) }
                                        .map { src -> StudioLayer(source=src,name=src.label(t),rect=StudioRect(.68f,.60f,.3f,.38f)) }
                                    current.copy(unified=true,layers=current.layers+added)
                                }
                            }
                        }
                        ActionButton(t("Captura de tela · ajustar enquadramento","Screen capture · adjust framing"),Modifier.fillMaxWidth(),enabled=navigationEnabled){if(persist())onCaptureSetup()}
                    }
                    "properties" -> if(layer!=null) {
                        TextButton(onClick={panel="layers"}) { Text(t("‹ Camadas","‹ Layers")) }
                        OutlinedTextField(layer.name,{v -> changeLayer{it.copy(name=v.take(80))}},enabled=editable,label={Text(t("Nome","Name"))},modifier=Modifier.fillMaxWidth(),singleLine=true)
                        if(layer.source in listOf(StudioSource.TEXT,StudioSource.QR,StudioSource.FRAME,StudioSource.BACKGROUND)) OutlinedTextField(layer.value,{v -> changeLayer{it.copy(value=v.take(if(layer.source==StudioSource.QR) 500 else if(layer.source in listOf(StudioSource.FRAME,StudioSource.BACKGROUND)) 9 else 160))}},
                            label={Text(when(layer.source){StudioSource.QR -> t("Conteúdo do QR","QR content"); StudioSource.FRAME,StudioSource.BACKGROUND -> t("Cor hexadecimal","Hex color"); else -> t("Texto","Text")})},enabled=editable&&!layer.locked,modifier=Modifier.fillMaxWidth())
                        val independentWeb=remember(layer.id,webRevision){layer.source==StudioSource.WEB&&StudioWebSessions.config(layer.id)!=null}
                        if(layer.source==StudioSource.WEB){
                            SectionTitle(t("Navegador independente","Independent browser"))
                            var url by remember(layer.id){mutableStateOf(StudioWebSessions.config(layer.id)?.url.orEmpty())}
                            OutlinedTextField(url,{url=it.take(4096)},label={Text(t("URL HTTPS privada","Private HTTPS URL"))},
                                modifier=Modifier.fillMaxWidth(),enabled=editable&&!layer.locked,singleLine=true,
                                visualTransformation=androidx.compose.ui.text.input.PasswordVisualTransformation())
                            ActionButton(t("Usar URL nesta camada","Use URL for this layer"),Modifier.fillMaxWidth(),enabled=editable&&!layer.locked&&url.isNotBlank()){
                                if(StudioWebSessions.set(layer.id,url)){webRevision++;error=null}
                                else error=t("Informe uma URL HTTPS válida.","Enter a valid HTTPS URL.")
                            }
                            if(independentWeb)ActionButton(t("Voltar ao navegador compartilhado","Use shared browser instead"),Modifier.fillMaxWidth(),enabled=editable&&!layer.locked){
                                StudioWebSessions.remove(layer.id);url="";webRevision++;error=null
                            }
                            Text(if(independentWeb)t("Instância independente configurada para esta camada.","Independent instance configured for this layer.") else t("Sem URL individual: usa o navegador compartilhado.","No individual URL: uses the shared browser."),color=Rek.Sub,fontSize=12.sp)
                            Text(t("A URL fica apenas na memória do aplicativo. Configure novamente após reiniciar. Salve e aplique a cena para abrir o navegador; a prévia não abre a página.","The URL stays only in app memory. Reconfigure after restart. Save and apply the scene to open the browser; the preview does not load the page."),color=Rek.Sub,fontSize=12.sp)
                        }
                        if(!independentWeb)layer.source.externalKind?.let { kind ->
                            if (kind !in externalLayers) Text(t("Fonte ainda não configurada. Prepare-a antes de iniciar a captura.",
                                "Source not configured yet. Prepare it before starting capture."),color=Rek.Amber,fontSize=12.sp)
                            Text(t("Configuração do sinal compartilhado. A posição do vídeo nesta cena é a da camada na prévia.",
                                "Shared feed setup. Position in this scene is determined by the preview layer."),color=Rek.Sub,fontSize=12.sp)
                            externalContent(kind)
                        }
                        Toggle(t("Visível","Visible"),null,layer.visible,editable) { v -> changeLayer{it.copy(visible=v)} }
                        Toggle(t("Bloquear","Lock"),null,layer.locked,editable) { v -> changeLayer{it.copy(locked=v)} }
                        Level(t("Opacidade","Opacity"),"${layer.opacity.toInt()}%",layer.opacity,0f..100f,enabled=editable&&!layer.locked) { v -> changeLayer{it.copy(opacity=v)} }
                        if(layer.source==StudioSource.CHAT) {
                            StudioChatStylePanel(layer.chatStyle,editable&&!layer.locked,t) { style -> changeLayer { it.copy(chatStyle=style) } }
                            Level(t("Mensagens visíveis","Visible messages"),layer.chatLines.toString(),layer.chatLines.toFloat(),1f..12f,enabled=editable&&!layer.locked,steps=10) { v -> changeLayer { it.copy(chatLines=v.toInt().coerceIn(1,12)) } }
                            Text(t("Chat público da plataforma. Sem conexão, a camada fica transparente na saída. Mensagens não são salvas no projeto.","Public platform chat. Without a connection, the layer is transparent in the output. Messages are not saved in the project."),color=Rek.Sub,fontSize=12.sp)
                            if(!status.offline&&!status.busy) ActionButton(t("Configurar chat","Configure chat"),Modifier.fillMaxWidth(),enabled=navigationEnabled) { if(persist()) onChatSetup() }
                        }
                        if(layer.source==StudioSource.AVATAR3D) {
                            SectionTitle(t("Modelo 3D","3D model"))
                            Level(t("Rotação horizontal","Horizontal rotation"),"${layer.modelYaw.toInt()}°",layer.modelYaw,-180f..180f,
                                enabled=editable&&!layer.locked) { v -> changeLayer { it.copy(modelYaw=v) } }
                            Toggle(t("Animação do modelo","Model animation"),t("Repete a primeira animação disponível no arquivo.","Loops the first animation available in the file."),
                                layer.modelAnimate,editable&&!layer.locked) { v -> changeLayer { it.copy(modelAnimate=v) } }
                            Toggle(t("Movimento pelo rosto","Face-driven motion"),
                                t("Usa a câmera frontal local para mover o enquadramento do avatar; requer autorização no início da sessão.",
                                    "Uses the local front camera to move avatar framing; requires authorization at session start."),
                                layer.modelTracking,editable&&!layer.locked) { v -> changeLayer { it.copy(modelTracking=v) } }
                            if(layer.modelTracking) {
                                Level(t("Força do movimento","Motion strength"),"${(layer.modelMotionStrength*100).toInt()}%",layer.modelMotionStrength,0f..1f,
                                    enabled=editable&&!layer.locked) { v -> changeLayer { it.copy(modelMotionStrength=v) } }
                                if(status.busy && !status.studioTracking) Text(t("Rastreamento não autorizado nesta sessão. Salve e reinicie a captura sem Facecam/rastreamento 2D.",
                                    "Tracking not authorized in this session. Save and restart capture without Facecam/2D tracking."),color=Rek.Amber,fontSize=12.sp)
                            }
                            StudioVrmPanel(layer.vrm,editable&&!layer.locked,t) { value -> changeLayer { it.copy(vrm=value) } }
                            Text(t("Expressões VRM 0.x/1.0 por morph targets. A boca reage ao nível da voz, não reconhece fonemas. Física Spring Bones experimental; MToon completo ainda não disponível.",
                                "VRM 0.x/1.0 morph-target expressions. Mouth responds to voice level, not phoneme recognition. Experimental Spring Bones; full MToon is not yet available."),color=Rek.Sub,fontSize=12.sp)
                        }
                        if(layer.mediaKind==StudioMediaKind.VIDEO) {
                            SectionTitle(t("Áudio da mídia","Media audio"))
                            Toggle(t("Silenciar vídeo","Mute video"),null,layer.audioMuted,editable&&!layer.locked) { v -> changeLayer{it.copy(audioMuted=v)} }
                            Level(t("Volume do vídeo","Video volume"),"${(layer.audioGain*100).toInt()}%",layer.audioGain,0f..1.5f,
                                enabled=editable&&!layer.locked&&!layer.audioMuted) { v -> changeLayer{it.copy(audioGain=v)} }
                            Text(t("O áudio é mixado na saída master. Salve e aplique a cena para ouvir na saída gravada/transmitida.",
                                "Audio is mixed into the master output. Save and apply the scene to hear it in the recording/broadcast."),
                                color=Rek.Sub,fontSize=12.sp)
                        }
                        SectionTitle(t("Tamanho e posição","Size and position"))
                        StudioRectPanel(layer.rect,editable&&!layer.locked,t){rect->changeLayer{it.copy(rect=rect)}}
                        if(layer.source in setOf(StudioSource.MEDIA,StudioSource.CAMERA,StudioSource.AVATAR2D,StudioSource.AVATAR3D,StudioSource.WEB,StudioSource.REMOTE)) {
                            StudioScaleSelector(layer.scaleMode,editable&&!layer.locked,t){mode->changeLayer{it.copy(scaleMode=mode)}}
                        }
                        ActionButton(t("Ocupar toda a composição","Use entire canvas"),Modifier.fillMaxWidth(),enabled=editable&&!layer.locked){changeLayer{it.copy(rect=StudioFraming.full)}}
                        Text(t("Toque para selecionar; arraste ou use dois dedos na prévia. Largura e altura podem ser ajustadas separadamente.","Tap to select; drag or pinch in the preview. Width and height can be adjusted independently."),color=Rek.Sub,fontSize=12.sp)
                        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            ActionButton("↑",Modifier.weight(1f),enabled=editable&&!layer.locked) { changeScene(sceneId){it.move(layer.id,1)} }
                            ActionButton("↓",Modifier.weight(1f),enabled=editable&&!layer.locked) { changeScene(sceneId){it.move(layer.id,-1)} }
                        }
                        ActionButton(t("Duplicar camada","Duplicate layer"),Modifier.fillMaxWidth(),enabled=editable) {
                            val dupe=layer.copy(id=studioId(),locked=false)
                            changeScene(sceneId){it.copy(layers=it.layers+dupe)}; selected=dupe.id
                        }
                        ActionButton(t("Remover camada","Remove layer"),Modifier.fillMaxWidth(),enabled=editable&&!layer.locked) {
                            if(layer.source==StudioSource.WEB)StudioWebSessions.remove(layer.id)
                            changeScene(sceneId){it.copy(layers=it.layers.filterNot { l -> l.id==layer.id })}; selected=null; panel="layers"
                        }
                    } else Text(t("Selecione uma camada.","Select a layer."),color=Rek.Sub)
                }
                if(importing) Text(t("Importando…","Importing…"),color=Rek.Sub)
            }
        }
    }
    val railButtons: @Composable ()->Unit = {
        for((id,label) in listOf("sources" to "+", "layers" to "▤", "scenes" to "▣")) {
            TextButton(onClick={panel=if(panel==id) "" else id;showProgram=false},enabled=navigationEnabled) {
                Column(horizontalAlignment=Alignment.CenterHorizontally) {
                    Text(label,color=if(panel==id) Rek.Accent else Rek.Text,fontSize=20.sp)
                    Text(when(id){"sources"->t("Fontes","Sources");"layers"->t("Camadas","Layers");else->t("Cenas","Scenes")},color=Rek.Sub,fontSize=11.sp)
                }
            }
        }
    }
    val programToggle: @Composable ()->Unit = {
        if(status.phase=="live") TextButton(onClick={showProgram=!showProgram;if(showProgram)panel=""},enabled=navigationEnabled) {
            Text(if(programVisible)t("Editar","Edit") else t("Ao vivo","Live"),color=Rek.Accent)
        }
    }
    Dialog(onDismissRequest={if(navigationEnabled&&(initial.isFailure||persist())) onExit()},
        properties=DialogProperties(usePlatformDefaultWidth=false,dismissOnClickOutside=false,dismissOnBackPress=navigationEnabled)) {
        Column(Modifier.fillMaxSize().background(Rek.Black)) {
            Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick={if(initial.isFailure||persist()) onExit()},enabled=navigationEnabled){Text("‹")}
                Column(Modifier.weight(1f)) {
                    Text(scene?.name ?: t("Editor de cenas","Scene editor"),color=Rek.Text,fontWeight=FontWeight.Bold)
                    Text(if(programVisible)t("Saída ao vivo · pode aparecer na captura","Live program · may appear in capture") else t("Prévia editável · fontes sem captura de tela","Editable preview · sources without screen capture"),color=Rek.Sub,fontSize=10.sp)
                }
                programToggle()
                TextButton(onClick={persist()},enabled=editable){Text(t("Salvar","Save"))}
            }
            if(initial.isFailure) Text(t("Não foi possível ler as cenas salvas. Os arquivos existentes foram preservados.","Could not read saved scenes. Existing files were preserved."),color=Rek.Amber,modifier=Modifier.padding(8.dp))
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                if(maxWidth>=600.dp && maxWidth>maxHeight) Row(Modifier.fillMaxSize(),verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.weight(1.3f).fillMaxHeight()){previewPane()}
                    if(panel.isNotEmpty()) Box(Modifier.weight(1f).fillMaxHeight()){panelPane()}
                    Column(Modifier.width(76.dp).fillMaxHeight().verticalScroll(rememberScrollState()),horizontalAlignment=Alignment.CenterHorizontally) {railButtons()}
                } else Column(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxWidth().weight(if(panel.isEmpty()) 1f else .85f)){previewPane()}
                    if(panel.isNotEmpty()) Box(Modifier.fillMaxWidth().weight(1.15f)){panelPane()}
                    Row(Modifier.fillMaxWidth().heightIn(min=56.dp).background(Rek.Black).horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){railButtons()}
                }
            }
            error?.let { Text(it,color=Rek.Amber,fontSize=12.sp,modifier=Modifier.padding(8.dp)) }
            if(status.phase=="live" && scene!=null) ActionButton(if(status.scenePending) t("Aplicando…","Applying…") else if (status.offline) t("Aplicar cena na gravação","Apply scene to recording") else t("Aplicar cena na live","Apply scene to live"),Modifier.fillMaxWidth().padding(8.dp),primary=true,enabled=editable&&!status.scenePending&&transitionReady) {
                if(persist()) context.startService(Intent(context,RekLiveService::class.java).setAction(RekLiveService.STUDIO_SCENE).putExtra("studioSceneId",scene.id).putExtra("sceneTransition",studioTransition.name).putExtra("sceneDuration",studioDuration.toInt()))
            }
            if(status.sceneIssue) Text(t("Não foi possível renderizar a cena.","Scene rendering failed."),color=Rek.Amber,fontSize=12.sp)
            if(status.phase!="live") Text(if (status.offline) t("Salve e aplique durante a gravação. A captura inicia em Gameplay.","Save and apply during recording. Capture starts in Gameplay.") else t("Salve e aplique durante a live. A captura inicia em Gameplay.","Save and apply during the live. Capture starts in Gameplay."),color=Rek.Sub,fontSize=11.sp,modifier=Modifier.padding(8.dp))
        }
    }
    deleteScene?.let { id ->
        AlertDialog(onDismissRequest={deleteScene=null},title={Text(t("Excluir cena?","Delete scene?"))},
            text={Text(t("A cena será removida. As mídias compartilhadas serão preservadas.","The scene will be removed. Shared media will be retained."))},
            confirmButton={TextButton(onClick={scenes.firstOrNull{it.id==id}?.layers?.filter{it.source==StudioSource.WEB}?.forEach{StudioWebSessions.remove(it.id)};scenes=scenes.filterNot{it.id==id};if(sceneId==id)sceneId=scenes.firstOrNull()?.id;selected=null;deleteScene=null}){Text(t("Excluir","Delete"))}},
            dismissButton={TextButton(onClick={deleteScene=null}){Text(t("Cancelar","Cancel"))}})
    }
}
