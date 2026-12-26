package com.poise.android.rek

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.activity.result.IntentSenderRequest
import android.provider.MediaStore
import android.widget.MediaController
import android.widget.VideoView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.poise.android.R
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread

class RekActivity : ComponentActivity() {
    private val updater by lazy { RekUpdater(this) }
    private var accessibilityEnabled by mutableStateOf(false)
    private var accessibilityConsent by mutableStateOf(false)
    private var screen by mutableStateOf(true)
    private var micEnabled by mutableStateOf(true)
    private var floating by mutableStateOf(false)
    private var floatingHidden by mutableStateOf(false)
    private var codec by mutableStateOf("H264")
    private var playbackEnabled by mutableStateOf(true)
    private var resolution by mutableStateOf(1080)
    private var fps by mutableStateOf(30)
    private var bitrate by mutableStateOf(8)
    private var videoOrientation by mutableStateOf("AUTO")
    private var voiceMix by mutableStateOf(1f)
    private var callMix by mutableStateOf(.65f)
    private var gameMix by mutableStateOf(.65f)
    private var masterMix by mutableStateOf(1f)
    private var duck by mutableStateOf(6f)
    private var autoBalance by mutableStateOf(true)
    private var controlMode by mutableStateOf("MIX")
    private var echoReduce by mutableStateOf(false)
    private var micNoFx by mutableStateOf(false)
    private val micPriority = "AUTO"
    private var source by mutableStateOf("MIC")
    private var gain by mutableStateOf(12f)
    private var agc by mutableStateOf(true)
    private var model by mutableStateOf("Off")
    private var gateMode by mutableStateOf("STANDARD")
    private var denoiseIntensity by mutableStateOf(100f)
    private var monitorEnabled by mutableStateOf(false)
    private var monitorVolume by mutableStateOf(0.5f)
    private var autoGallery by mutableStateOf(true)
    private var useShizuku by mutableStateOf(false)
    private var hybridMic by mutableStateOf(false)
    private var permissionError by mutableStateOf("")
    private var gallerySaving by mutableStateOf(false)
    private var galleryVersion by mutableIntStateOf(0)
    private val deleteRequest = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { galleryVersion++ }
    private val videoPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { galleryVersion++ }
    private val pt get() = Locale.getDefault().language == "pt"
    private fun t(a: String, b: String) = if (pt) a else b

    private val projectionPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) launchCapture(result.data)
        else permissionError = t("Captura de tela cancelada.", "Screen capture cancelled.")
    }
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) begin() else permissionError = t("Permissão de microfone negada.", "Microphone permission denied.")
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        requestMic() // Android permits foreground recording even if notification permission is denied.
    }

    override fun onResume() {
        super.onResume()
        accessibilityEnabled = RekControlAccessibilityService.isEnabled(this)
        ShizukuBridge.refresh()
        galleryVersion++
        updater.check(false)
    }
    override fun onPause() { super.onPause(); saveSettings() }
    private val prefs get() = getSharedPreferences("rek_settings", MODE_PRIVATE)
    private fun loadSettings() {
        val p = prefs
        screen = p.getBoolean("screen", true); floating = p.getBoolean("floating", false); floatingHidden = p.getBoolean("floatingHidden", false)
        codec = p.getString("codec", "H264")?.takeIf { it in listOf("H264", "H265") } ?: "H264"
        micEnabled=p.getBoolean("mic",true)
        playbackEnabled=p.getBoolean("playback",true)
        resolution = p.getInt("resolution", 1080).takeIf { it in listOf(480, 720, 1080, 1440) } ?: 1080
        fps = p.getInt("fps", 30).takeIf { it in listOf(24, 30, 60) } ?: 30
        bitrate = p.getInt("bitrate", 8).coerceIn(2, 24)
        videoOrientation = VideoResolution.recordingFormat(
            p.getString("videoOrientation", null), p.getBoolean("autoRotate", true),
            if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) "LANDSCAPE" else "PORTRAIT")
        voiceMix = p.getFloat("voiceMix", 1f).coerceIn(0f, 1.5f); callMix = p.getFloat("callMix", 0.65f).coerceIn(0f, 1.5f); gameMix = p.getFloat("gameMix", 0.65f).coerceIn(0f, 1.5f)
        masterMix = p.getFloat("masterMix", 1f).coerceIn(0f, 1.5f)
        duck = p.getFloat("duck", 6f).coerceIn(0f, 12f)
        autoBalance = p.getBoolean("autoBalance", true)
        echoReduce = false // 2.0: opcao removida da aba
        micNoFx = false // beta15 experimental worsened call; beta16 dual replaces it
        // Smart Mic replaces persisted Solo/Call choices.
        controlMode = LiveVolumeControl.mode(p.getString("controlMode", null) ?: if (p.getBoolean("followMediaVolume", false)) "ADVANCED" else "MIX")
        source = p.getString("source", "MIC")?.takeIf { it in MicSources.ALL } ?: "MIC"
        gain = p.getFloat("gain", 12f).coerceIn(0f, 30f); agc = p.getBoolean("agc", true)
        model = p.getString("model", "Off")?.takeIf { it in listOf("Off", "DF3", "GTCRN") } ?: "Off"
        gateMode = p.getString("gateMode", "STANDARD")?.takeIf { it in listOf("OFF", "LIGHT", "STANDARD", "STRONG") } ?: "STANDARD"
        // beta8 crash guard: never let a prefs type mismatch kill startup
        denoiseIntensity = runCatching { p.getFloat("denoiseIntensity", 100f) }.getOrDefault(100f).let { if (it.isFinite()) it.coerceIn(0f, 100f) else 100f }
        monitorEnabled = false // beta9: monitoring never auto-starts; Pedro enables it in settings
        monitorVolume = runCatching { p.getFloat("monitorVolume", 0.5f) }.getOrDefault(0.5f).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0.5f }
        autoGallery = p.getBoolean("autoGallery", true)
        useShizuku = p.getBoolean("shizuku", false)
        hybridMic = p.getBoolean("hybridMic", false)
    }
    private fun saveSettings() {
        prefs.edit().putBoolean("screen", screen).putBoolean("mic", micEnabled).putBoolean("floating", floating).putBoolean("floatingHidden", floatingHidden)
            .putString("codec", codec).putBoolean("playback", playbackEnabled).putInt("resolution", resolution).putInt("fps", fps)
            .putInt("bitrate", bitrate).putBoolean("autoRotate", videoOrientation == "AUTO").putString("videoOrientation", videoOrientation).putFloat("voiceMix", voiceMix).putFloat("callMix", callMix).putFloat("gameMix", gameMix).putFloat("masterMix", masterMix).putFloat("duck", duck).putBoolean("autoBalance", autoBalance).putString("controlMode", controlMode).putBoolean("echoReduce", echoReduce).putBoolean("micNoFx", micNoFx).putString("micPriority", micPriority)
            .putString("source", source).putFloat("gain", gain).putBoolean("agc", agc).putString("model", model).putString("gateMode", gateMode).putFloat("denoiseIntensity", denoiseIntensity).putBoolean("monitorEnabled", monitorEnabled).putFloat("monitorVolume", monitorVolume)
            .putBoolean("autoGallery", autoGallery).putBoolean("shizuku", useShizuku).putBoolean("hybridMic", hybridMic)
            .apply()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { loadSettings() }
        runCatching { ShizukuBridge.init() }
        window.statusBarColor = android.graphics.Color.BLACK
        window.navigationBarColor = android.graphics.Color.BLACK
        setContent {
            val s by MicService.state.collectAsState()
            var homeVideo by remember { mutableStateOf<RekVideo?>(null) }
            var tab by remember { mutableIntStateOf(0) } // beta9: never restore saved tab on startup
            MaterialTheme(colorScheme = darkColorScheme(primary = Rek.Primary, onPrimary = Color.Black, secondary = Rek.Accent, background = Rek.Black,
                onBackground = Rek.Text, surface = Rek.Card, onSurface = Rek.Text, surfaceVariant = Rek.CardHigh,
                onSurfaceVariant = Rek.Sub, error = Rek.Red, outline = Rek.Line)) {
                Scaffold(containerColor = Rek.Black, contentColor = Rek.Text,
                    topBar = { Column { Header(s); HorizontalDividerCompat() } },
                    bottomBar = { BottomBar(tab) { homeVideo=null;tab = it } }) { pad ->
                    key(tab) {
                        val pageScroll = rememberScrollState()
                        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(pageScroll)
                            .padding(horizontal = 18.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            when (tab) {
                                0 -> HomeTab(s,{tab=5}) { video -> homeVideo=video;tab=1 }
                                1 -> GalleryTab(s,homeVideo) { homeVideo=null }
                                5 -> {
                                    PageHeading(t("Gravação", "Recording"), t("Configure e grave sua tela.", "Set up and record your screen."))
                                    Hero(s)
                                    if (s.active && !s.finalizing) LiveCard(s)
                                    else if (!s.finalizing) SourcesCard()
                                    if (!s.finalizing) {
                                        SectionTitle(t("Áudio e microfone","Audio and microphone"))
                                        CallDrawer(s)
                                        VoiceDrawer(s)
                                        MixDrawer(s)
                                        SectionTitle(t("Vídeo e armazenamento","Video and storage"))
                                        VideoDrawer(s)
                                        SaveDrawer(s)
                                    }
                                    Result(s)
                                }
                                2 -> {
                                    PageHeading(t("Ajustes", "Settings"), t("Seu REK, do seu jeito.", "Make REK yours."))
                                    RekUpdatePanel(updater, s.active || s.finalizing, ::t)
                                    WorkspaceShortcut(t("Diagnóstico", "Diagnostics"), t("Permissões, rotas e relatório", "Permissions, routing and report"), 3, Modifier.fillMaxWidth()) { tab = 3 }
                                    Text("REK " + versionName(), color = Rek.Sub, fontSize = 12.sp, modifier = Modifier.padding(4.dp))
                                }
                                else -> {
                                    TextButton(onClick = { tab = 2 }) { Text(t("‹ Voltar aos ajustes", "‹ Back to settings"), color = Rek.Accent) }
                                    PageHeading(t("Diagnóstico", "Diagnostics"), t("Informações técnicas da sessão.", "Technical session information."))
                                    DiagnosticTab(s)
                                }
                            }
                        }
                    }
                    if (accessibilityConsent) ConsentDialog()
                    else RekUpdateDialog(updater, s.active || s.finalizing, ::t)
                }
            }
        }
    }

    @Composable private fun BottomBar(tab: Int, onTab: (Int) -> Unit) {
        Column(Modifier.fillMaxWidth().background(Rek.Black).navigationBarsPadding()) {
            HorizontalDividerCompat()
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to t("Início", "Home"), 5 to t("Gravação", "Recording"), 1 to t("Galeria","Gallery"), 2 to t("Ajustes", "Settings")).forEach { (i, label) ->
                    val selected = tab == i || tab == 3 && i == 2
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                        .background(if (selected) Rek.Primary.copy(alpha = .13f) else Color.Transparent)
                        .selectable(selected, role = Role.Tab) { onTab(i) }
                        .padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        WorkspaceIcon(i, if (selected) Rek.Primary else Rek.Sub)
                        Text(label, color = if (selected) Rek.Accent else Rek.Sub, fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
                    }
                }
            }
        }
    }

    @Composable private fun Header(s: ProbeState) {
        Row(Modifier.fillMaxWidth().background(Rek.Black).statusBarsPadding().padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Image(painterResource(R.drawable.rek_icon), contentDescription = "REK", modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)))
            Column(Modifier.weight(1f)) {
                Text("REK", fontFamily = Rek.Display, fontWeight = FontWeight.Bold, fontSize = 29.sp, lineHeight = 29.sp)
                Text("Record. Relive. Repeat.", color = Rek.Sub, fontSize = 11.sp)
            }
            val (label, color) = when {
                s.finalizing -> t("Salvando", "Saving") to Rek.Accent
                s.active && s.paused -> t("Pausado", "Paused") to Rek.Amber
                s.active -> "REC" to Rek.Red
                else -> t("Pronto", "Ready") to Rek.Green
            }
            StatusPill(label, color)
        }
    }

    /** Home is a small activity feed, not another copy of the navigation or recorder. */
    @Composable private fun HomeTab(s:ProbeState,onRecord:()->Unit,onRecent:(RekVideo)->Unit) {
        val busy=s.active||s.finalizing
        val recent by produceState<List<RekVideo>?>(null,galleryVersion,s.video,s.galleryUri,busy) {
            if(!busy) value=withContext(Dispatchers.IO) {
                GalleryRepo.list(this@RekActivity).filter{it.durationMs>0&&it.bytes>0}.take(1)
            }
        }
        PageHeading(t("Início","Home"),t("Seus momentos, em replay.","Your moments, on replay."))
        if(busy) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Rek.Card)
                .border(1.dp,Rek.Primary.copy(alpha=.4f),RoundedCornerShape(24.dp)).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    Box(Modifier.size(9.dp).clip(CircleShape).background(if(s.paused)Rek.Amber else Rek.Primary))
                    Text(when{ s.finalizing->t("Salvando gravação","Saving recording");s.paused->t("Gravação pausada","Recording paused");else->t("Gravação em andamento","Recording in progress") },color=Rek.Text,fontWeight=FontWeight.SemiBold,fontSize=16.sp)
                }
                Text(clock(s.seconds),fontFamily=Rek.Display,fontWeight=FontWeight.Bold,fontSize=38.sp,color=Rek.Text)
                s.saveProgress?.takeIf{s.finalizing}?.let{progress->
                    Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)).background(Rek.Line)){
                        Box(Modifier.fillMaxWidth(progress.coerceIn(0f,1f)).fillMaxHeight().background(Rek.Primary))
                    }
                }
                ActionButton(t("Acompanhar gravação","View recording"),Modifier.fillMaxWidth(),primary=true){onRecord()}
            }
        }else {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
                .background(Brush.horizontalGradient(listOf(Rek.PrimaryDark.copy(alpha=.28f),Rek.Card)))
                .border(1.dp,Rek.Primary.copy(alpha=.25f),RoundedCornerShape(22.dp))
                .clickable(role=Role.Button,onClick=onRecord).padding(16.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)){
                Box(Modifier.size(48.dp).clip(CircleShape).background(Rek.Primary.copy(alpha=.14f)),contentAlignment=Alignment.Center){
                    WorkspaceIcon(5,Rek.Primary)
                }
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)){
                    Text(t("Nova gravação","New recording"),color=Rek.Text,fontSize=20.sp,fontWeight=FontWeight.Bold)
                    Text("${resolution}p · $fps FPS · $codec",color=Rek.Sub,fontSize=12.sp)
                }
                Text("›",color=Rek.Primary,fontSize=28.sp)
            }
        }
        SectionTitle(t("Último momento","Last moment"))
        val video=recent?.firstOrNull()
        when {
            video!=null -> {
                val thumb by produceState<android.graphics.Bitmap?>(null,video.uri,video.dateMs) {
                    value=withContext(Dispatchers.IO){GalleryRepo.thumbnail(this@RekActivity,video)}
                }
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Rek.Card)
                    .border(1.dp,Rek.Line,RoundedCornerShape(22.dp))
                    .clickable(enabled=!busy,role=Role.Button,onClickLabel=t("Reproduzir gravação","Play recording")){onRecent(video)},
                    verticalArrangement=Arrangement.spacedBy(0.dp)){
                    Box(Modifier.fillMaxWidth().aspectRatio(16f/9f).background(Rek.CardHigh),contentAlignment=Alignment.Center){
                        thumb?.let{Image(it.asImageBitmap(),contentDescription=null,contentScale=ContentScale.Fit,modifier=Modifier.fillMaxSize())}
                        Box(Modifier.size(48.dp).clip(CircleShape).background(Color.Black.copy(alpha=.65f)),contentAlignment=Alignment.Center){
                            Icon(Icons.Default.PlayArrow,contentDescription=t("Reproduzir","Play"),tint=Color.White,modifier=Modifier.size(30.dp))
                        }
                        Text(clock(video.durationMs/1000),color=Color.White,fontSize=12.sp,fontWeight=FontWeight.SemiBold,
                            modifier=Modifier.align(Alignment.BottomEnd).padding(10.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha=.7f)).padding(horizontal=8.dp,vertical=4.dp))
                    }
                    Row(Modifier.fillMaxWidth().padding(14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)){
                            Text(t("Última gravação","Latest recording"),fontWeight=FontWeight.SemiBold,fontSize=15.sp,color=Rek.Text)
                            Text(SimpleDateFormat(if(pt)"dd/MM · HH:mm" else "MMM d · HH:mm",Locale.getDefault()).format(Date(video.dateMs))+" · "+GalleryRepo.sizeLabel(video.bytes),color=Rek.Sub,fontSize=12.sp)
                        }
                        Text("›",color=Rek.Accent,fontSize=22.sp)
                    }
                }
            }
            busy -> Text(t("O próximo vídeo aparecerá aqui ao terminar.","Your next video will appear here when it finishes."),color=Rek.Sub,fontSize=13.sp)
            recent==null -> Box(Modifier.fillMaxWidth().height(124.dp),contentAlignment=Alignment.Center){CircularProgressIndicator(Modifier.size(24.dp),color=Rek.Primary,strokeWidth=2.dp)}
            else -> Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Rek.Card)
                .border(1.dp,Rek.Line,RoundedCornerShape(22.dp)).padding(22.dp),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(10.dp)){
                WorkspaceIcon(1,Rek.Sub)
                Text(t("Seu primeiro replay começa aqui","Your first replay starts here"),color=Rek.Text,fontSize=16.sp,fontWeight=FontWeight.SemiBold,textAlign=TextAlign.Center)
                Text(t("Quando você salvar um vídeo, poderá revê-lo direto desta tela.","After saving a video, you can replay it right here."),color=Rek.Sub,fontSize=13.sp,textAlign=TextAlign.Center)
            }
        }
    }

    @Composable private fun HorizontalDividerCompat() {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Rek.Line))
    }

    @Composable private fun PageHeading(title: String, subtitle: String) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = Rek.Text, fontSize = 27.sp, lineHeight = 31.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = Rek.Sub, fontSize = 13.sp)
        }
    }

    @Composable private fun WorkspaceIcon(kind: Int, tint: Color) {
        Canvas(Modifier.size(24.dp)) {
            val d = size.width
            val sw = d * .08f
            when (kind) {
                0 -> {
                    val house = androidx.compose.ui.graphics.Path().apply {
                        moveTo(d*.08f,d*.44f); lineTo(d*.5f,d*.08f); lineTo(d*.92f,d*.44f)
                        lineTo(d*.79f,d*.44f); lineTo(d*.79f,d*.9f); lineTo(d*.21f,d*.9f)
                        lineTo(d*.21f,d*.44f); close()
                    }
                    drawPath(house,tint,style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
                }
                5 -> {
                    drawCircle(tint, d * .42f, style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
                    drawCircle(tint, d * .23f)
                }
                1 -> {
                    drawRoundRect(tint, Offset(d * .08f, d * .17f), androidx.compose.ui.geometry.Size(d * .84f, d * .66f),
                        androidx.compose.ui.geometry.CornerRadius(d * .1f), style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
                    val triangle = androidx.compose.ui.graphics.Path().apply {
                        moveTo(d * .42f, d * .34f); lineTo(d * .68f, d * .5f); lineTo(d * .42f, d * .66f); close()
                    }
                    drawPath(triangle, tint)
                }
                3 -> {
                    drawCircle(tint, d * .4f, style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
                    drawCircle(tint, d * .045f, Offset(d * .5f, d * .31f))
                    drawLine(tint, Offset(d * .5f, d * .47f), Offset(d * .5f, d * .71f), sw, StrokeCap.Round)
                }
                else -> {
                    repeat(3) { i ->
                        val y = d * (.24f + i * .26f)
                        drawLine(tint, Offset(d * .13f, y), Offset(d * .87f, y), sw, StrokeCap.Round)
                        drawCircle(Rek.Black, d * .11f, Offset(d * (if (i == 1) .65f else .35f), y))
                        drawCircle(tint, d * .1f, Offset(d * (if (i == 1) .65f else .35f), y))
                    }
                }
            }
        }
    }

    @Composable private fun WorkspaceShortcut(title: String, subtitle: String, kind: Int, modifier: Modifier, onClick: () -> Unit) {
        Column(modifier.clip(RoundedCornerShape(18.dp)).background(Rek.Card)
            .border(1.dp, Rek.Line, RoundedCornerShape(18.dp)).clickable(role = Role.Button, onClick = onClick).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Box(Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(Rek.Primary.copy(alpha = .12f)), contentAlignment = Alignment.Center) {
                    WorkspaceIcon(kind, Rek.Accent)
                }
                Text("›", color = Rek.Sub, fontSize = 22.sp)
            }
            Text(title, color = Rek.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = Rek.Sub, fontSize = 12.sp)
        }
    }

    @Composable private fun StatCard(label: String, value: String, modifier: Modifier) {
        Column(modifier.clip(RoundedCornerShape(18.dp)).background(Rek.Card).border(1.dp, Rek.Line, RoundedCornerShape(18.dp)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(label, color = Rek.Sub, fontSize = 12.sp)
            Text(value, color = Rek.Text, fontSize = 25.sp, fontFamily = Rek.Display, fontWeight = FontWeight.Bold)
        }
    }

    @Composable private fun Hero(s: ProbeState) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp))
            .background(Brush.verticalGradient(listOf(Color(0xFF191012), Rek.Card, Rek.Card)))
            .border(1.dp, if (s.active && !s.paused) Rek.Primary.copy(alpha = .65f) else Rek.Line, RoundedCornerShape(26.dp))
            .padding(vertical = 20.dp, horizontal = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(t("CAPTURA", "CAPTURE"), color = Rek.Sub, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.8.sp)
                Badge(codec + " · " + fps + " FPS", Rek.Accent)
            }
            val seconds = s.seconds.takeIf { s.active || s.finalizing } ?: 0
            Text(String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60),
                fontFamily = Rek.Display, fontWeight = FontWeight.Bold, fontSize = 48.sp,
                color = if (s.paused) Rek.Sub else Rek.Text, lineHeight = 48.sp, letterSpacing = 1.5.sp)
            RecordButton(s.active, s.finalizing, s.paused) {
                if (s.active) startService(Intent(this@RekActivity, MicService::class.java).setAction(MicService.STOP)) else requestPermissionsForTest()
            }
            if (s.active && !s.finalizing) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (s.screenReady) ActionButton(if (s.paused) t("Continuar", "Resume") else t("Pausar", "Pause"), Modifier.weight(1f)) {
                        startService(Intent(this@RekActivity, MicService::class.java).setAction(MicService.PAUSE)) }
                    if (s.hasMic) ActionButton(if (s.micMuted) t("Ativar voz", "Unmute") else t("Mutar voz", "Mute voice"), Modifier.weight(1f)) {
                        startService(Intent(this@RekActivity, MicService::class.java).setAction(MicService.MUTE)) }
                }
            } else {
                Text(if (s.finalizing) t("Salvando vídeo…", "Saving video…") + (s.saveProgress?.let { " ${(it * 100).toInt()}%" } ?: "") else t("Iniciar gravação", "Start recording"),
                    color = Rek.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                s.saveProgress?.takeIf { s.finalizing }?.let { p ->
                    Box(Modifier.fillMaxWidth(0.7f).height(6.dp).clip(RoundedCornerShape(50)).background(Rek.Line)) {
                        Box(Modifier.fillMaxWidth(p.coerceIn(0f, 1f)).fillMaxHeight().clip(RoundedCornerShape(50)).background(Rek.Brand))
                    }
                }
                if (!s.finalizing) Text(listOfNotNull("${resolution}p", "$fps FPS", if (useShizuku) "Shizuku" else null, if (autoGallery) t("Galeria", "Gallery") else null).joinToString("  ·  "),
                    color = Rek.Sub, fontSize = 12.sp)
            }
            if (permissionError.isNotEmpty()) Text(permissionError, color = Rek.Red, fontSize = 13.sp, textAlign = TextAlign.Center)
        }
    }

    /** What gets recorded, as a 2x2 grid of toggle tiles. */
    @Composable private fun SourcesCard() {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionTitle(t("O que gravar", "What to record"), Modifier.padding(start = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Tile(t("Tela", "Screen"), t("Vídeo", "Video"), screen, true, Modifier.weight(1f)) { screen = !screen; if (!screen) micEnabled = true }
                Tile(t("Microfone", "Microphone"), t("Sua voz", "Your voice"), micEnabled, screen, Modifier.weight(1f)) { micEnabled = !micEnabled }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Tile(t("Jogo e call", "Game & call"), t("Áudio interno", "Internal audio"), playbackEnabled && screen, screen, Modifier.weight(1f)) { playbackEnabled = !playbackEnabled }
                Tile(t("Painel", "Panel"), t("Controles no jogo", "In-game controls"), floating, true, Modifier.weight(1f)) { toggleFloating(!floating) }
            }
        }
    }

    /** One short card with what is missing for recording calls; details live in Settings › Call. */
    @Composable private fun CallReadyCard(openSettings: () -> Unit) {
        val st by ShizukuBridge.status.collectAsState()
        val ready = useShizuku && st == ShizukuBridge.Status.READY
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Rek.Card)
            .border(1.dp, if (ready) Rek.Green.copy(alpha = 0.35f) else Rek.Line, RoundedCornerShape(20.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Smart Mic", fontFamily = Rek.Display, fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.weight(1f))
                StatusPill(if (ready) t("Autorizado", "Authorized") else t("Falta ajustar", "Needs setup"), if (ready) Rek.Green else Rek.Amber)
            }
            Text(when {
                ready -> t("Shizuku autorizado. A captura será verificada durante a gravação; a compatibilidade depende do aparelho e do app.", "Shizuku authorized. Capture is checked while recording; compatibility depends on the device and app.")
                !useShizuku && st == ShizukuBridge.Status.READY -> t("O Shizuku está pronto. Ligue o uso dele para gravar a call.", "Shizuku is ready. Turn it on to record calls.")
                st == ShizukuBridge.Status.NEEDS_PERMISSION || st == ShizukuBridge.Status.DENIED -> t("Falta permitir o REK no Shizuku.", "REK still needs Shizuku permission.")
                else -> t("Abra o Shizuku e toque em Iniciar (precisa repetir depois de reiniciar o celular).", "Open Shizuku and tap Start (needed again after every reboot).")
            }, color = Rek.Sub, fontSize = 14.sp)
            if (!ready) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    st == ShizukuBridge.Status.READY -> ActionButton(t("Usar Shizuku", "Use Shizuku"), Modifier.weight(1f), primary = true) { useShizuku = true }
                    st == ShizukuBridge.Status.NEEDS_PERMISSION -> ActionButton(t("Permitir", "Allow"), Modifier.weight(1f), primary = true) { ShizukuBridge.requestPermission() }
                    else -> ActionButton(t("Abrir Shizuku", "Open Shizuku"), Modifier.weight(1f), primary = true) { openShizuku() }
                }
                ActionButton(t("Detalhes", "Details"), Modifier.weight(1f)) { openSettings() }
            }
        }
    }

    /**
     * OBS-style mixer channel (Beta 22, fluid bars since the split-channel update): live VU bar (green/yellow/red),
     * held peak marker, clip lamp + ESTOUROU badge, volume slider and mute. Levels are
     * post-fader. When the backend really captures the call on its own track
     * (ProbeState.splitInternal) the mixer shows three honest channels — voice, call, game;
     * otherwise game + call arrive already mixed, so it shows two and never fakes a third.
     * [peakOf] picks this channel's peak out of each MicService.mixerLevels sample
     * (~50 ms / 20 Hz); [fallbackPeakDb] is the same peak from the slower ProbeState tick,
     * used only while a sample carries no value for this channel.
     */
    @Composable private fun MixerChannel(key: String, title: String, level: Float, muted: Boolean,
                                         note: String?, peakOf: (MixerLevels) -> Float?, fallbackPeakDb: Float?,
                                         onLevel: (Float) -> Unit, onMute: () -> Unit,
                                         meterLevel: Float = level) {
        var clipping by remember(key) { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Rek.CardHigh)
            .border(1.dp, if (muted) Rek.Primary.copy(alpha = .4f) else Rek.Line, RoundedCornerShape(16.dp)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, color = Rek.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (clipping) Badge(t("ESTOUROU", "CLIP"), Rek.Red)
                Text(note ?: if (muted) t("mutado", "muted") else "${(level * 100).toInt()}%",
                    color = if (muted) Rek.Red else Rek.Cyan, fontSize = 14.sp, fontFamily = Rek.Display, fontWeight = FontWeight.Bold)
            }
            LiveVu(key, meterLevel, muted, peakOf, fallbackPeakDb) { clipping = it }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Slider(level, onLevel, valueRange = 0f..1.5f, modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Rek.Sky,
                        inactiveTrackColor = Rek.Line))
                ActionButton(if (muted) t("Ativar", "Unmute") else t("Mutar", "Mute"), primary = muted) { onMute() }
            }
        }
    }

    /**
     * The bar itself, animated once per display frame (~60 fps) from the backend's 20 Hz
     * peak samples: MeterSmoother attacks instantly on a louder sample and decays at
     * 30 dB/s between samples, so it no longer steps at the old 250 ms state tick.
     * PeakHold is fed once per new sample (not per frame, or the held peak and the clip
     * latch would keep re-arming on the same sample); between samples only its decay is
     * re-read. If samples stop arriving (paused/finalizing), the bar decays to silence
     * instead of freezing lit. Only this composable recomposes per frame.
     */
    @Composable private fun LiveVu(key: String, level: Float, muted: Boolean,
                                   peakOf: (MixerLevels) -> Float?, fallbackPeakDb: Float?,
                                   onClipping: (Boolean) -> Unit) {
        val smoother = remember(key) { MeterSmoother() }
        val hold = remember(key) { PeakHold() }
        var shownDb by remember(key) { mutableStateOf<Float?>(null) }
        var heldPeak by remember(key) { mutableStateOf<Float?>(null) }
        var clipping by remember(key) { mutableStateOf(false) }
        val levelNow by rememberUpdatedState(level)
        val mutedNow by rememberUpdatedState(muted)
        val peakOfNow by rememberUpdatedState(peakOf)
        val fallbackNow by rememberUpdatedState(fallbackPeakDb)
        val onClippingNow by rememberUpdatedState(onClipping)
        LaunchedEffect(key) {
            var lastSample: Pair<Long, Float?>? = null
            var lastSampleFrameMs = 0L
            var lastAtMs: Long? = null
            var lastAtMsFrameMs = 0L
            var rawPeak: Float? = null
            while (true) withFrameMillis { frameMs ->
                val levels = MicService.mixerLevels.value
                if (levels.atMs != lastAtMs) { lastAtMs = levels.atMs; lastAtMsFrameMs = frameMs }
                val sample = levels.atMs to fallbackNow
                if (sample != lastSample) {
                    lastSample = sample; lastSampleFrameMs = frameMs
                    // If the 20 Hz samples ever stall, fall back to the ProbeState peak
                    // instead of freezing on the last mixerLevels value.
                    rawPeak = if (frameMs - lastAtMsFrameMs <= 500L) peakOfNow(levels) ?: fallbackNow else fallbackNow
                    hold.update(MixerMath.postFader(rawPeak, levelNow, mutedNow), frameMs)
                }
                val fresh = frameMs - lastSampleFrameMs <= 500L
                shownDb = smoother.update(
                    if (fresh) MixerMath.postFader(rawPeak, levelNow, mutedNow) else null, frameMs)
                heldPeak = hold.update(null, frameMs)
                clipping = hold.clipping(frameMs)
                onClippingNow(clipping)
            }
        }
        VuMeter(shownDb, heldPeak, clipping, muted)
    }

    @Composable private fun LiveCard(s: ProbeState) {
        // Keep the sliders in sync when the floating panel changes levels during the recording.
        LaunchedEffect(s.seconds, s.active) {
            if (s.active) { voiceMix = MicService.voiceLevel; callMix = MicService.callLevel; gameMix = MicService.gameLevel; autoBalance = MicService.autoBalance }
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Rek.Card).border(1.dp, Rek.Line, RoundedCornerShape(20.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SectionTitle(if (s.controlMode == "BASIC") t("Controle pelo celular", "Phone volume control") else t("Mixer ao vivo", "Live mixer"))
            if (s.controlMode == "BASIC") Text(t("Modo Básico: use os botões de volume do celular — mídia controla o jogo, volume da chamada controla os amigos (call separada). Mixer desativado neste modo. Jogo agora: ${"%.0f".format(s.mediaGain * 100)}% · Call agora: ${"%.0f".format(s.callGain * 100)}%.",
                "Basic mode: use the phone volume buttons — media controls the game, call volume controls friends (split call). Mixer disabled in this mode."), color = Rek.Sub, fontSize = 13.sp)
            if (s.controlMode != "BASIC") {
            if (s.hasMic) MixerChannel("voice", t("Minha voz", "My voice"), voiceMix, s.micMuted,
                when { s.callBlocked -> t("pausada p/ proteger a call", "paused to protect call")
                       s.silenced == true -> t("silenciada pelo Android", "silenced by Android"); else -> null },
                peakOf = { it.voicePeakDb }, fallbackPeakDb = s.voicePeakDb,
                onLevel = { voiceMix = it; MicService.voiceLevel = it
                    // Manual voice adjustment wins over automatic balance for this recording.
                    if (autoBalance) { autoBalance = false; MicService.autoBalance = false } },
                onMute = { startService(Intent(this@RekActivity, MicService::class.java).setAction(MicService.MUTE)) })
            if (s.hasPlayback && s.splitInternal) {
                MixerChannel("call", t("Call (amigos)", "Call (friends)"), callMix, s.callMuted,
                    if (s.controlMode != "MIX") "${(callMix * 100).toInt()}% × chamada ${(s.callGain * 100).toInt()}%" else null,
                    peakOf = { it.callPeakDb }, fallbackPeakDb = s.callPeakDb,
                    onLevel = { callMix = it; MicService.callLevel = it },
                    onMute = { MicService.toggleCallMute() },
                    meterLevel = callMix * s.callGain)
                MixerChannel("game", t("Jogo", "Game"), gameMix, s.internalMuted,
                    if (s.followMediaVolume) "${(gameMix * 100).toInt()}% × mídia ${(s.mediaGain * 100).toInt()}%" else null,
                    peakOf = { it.gamePeakDb }, fallbackPeakDb = s.gamePeakDb ?: s.playbackPeakDb,
                    onLevel = { gameMix = it; MicService.gameLevel = it },
                    onMute = { MicService.toggleInternalMute() },
                    meterLevel = gameMix * s.mediaGain)
            } else if (s.hasPlayback) MixerChannel("game",
                if (s.shizuku?.contains("call") == true) t("Jogo + call (amigos)", "Game + call (friends)")
                else t("Áudio interno (jogo)", "Internal audio (game)"),
                gameMix, s.internalMuted,
                if (s.followMediaVolume) "${(gameMix * 100).toInt()}% × mídia ${(s.mediaGain * 100).toInt()}%" else null,
                peakOf = { it.gamePeakDb }, fallbackPeakDb = s.playbackPeakDb,
                onLevel = { gameMix = it; MicService.gameLevel = it },
                onMute = { MicService.toggleInternalMute() },
                meterLevel = gameMix * s.mediaGain)
            }
            if (s.controlMode != "BASIC") Text(t("Barrinha verde = bom, amarela = alto, vermelha = estourando. O risquinho branco é o pico. Mutar silencia o canal só na gravação, no trecho em que ficar mutado; você continua ouvindo o jogo e a call, e os amigos continuam te ouvindo. Mexer no volume da voz desliga o equilíbrio automático nesta gravação.",
                "Green = good, yellow = loud, red = clipping. The white tick is the held peak. Muting silences the channel only in the recording, for exactly the stretch it stays muted; you keep hearing the game and the call, and friends keep hearing you. Moving the voice slider turns automatic balance off for this recording."),
                color = Rek.Sub, fontSize = 12.sp)
            if(s.callBlocked) Text(t("Protegendo seu voice chat: microfone do REK temporariamente liberado para o jogo. A tela e o áudio interno continuam sendo gravados.","Protecting voice chat: REK temporarily released the microphone to the game. Screen and internal audio continue recording."),color=Rek.Amber,fontSize=12.sp)
            val shz = s.shizuku
            when {
                shz != null && (shz.startsWith("failed") || shz == "unavailable") -> Text("Shizuku: $shz", color = Rek.Amber, fontSize = 12.sp)
                shz != null -> Badge("Shizuku · $shz", Rek.Green)
                s.inCall && !s.accessibility -> Text(t("Call detectada sem Shizuku: sua voz pode não entrar.", "Call detected without Shizuku: your voice may be missing."), color = Rek.Amber, fontSize = 12.sp)
            }
            Level(t("Sensibilidade do mic", "Mic sensitivity"), "+${gain.toInt()} dB", gain, 0f..30f) { gain = it; MicService.liveGain = it }
        }
    }

    /** In-app gallery (Beta 20): REK recordings from Movies/REK and videos kept only in the app. */
    @Composable private fun GalleryTab(s: ProbeState, initialVideo:RekVideo?=null, onInitialConsumed:()->Unit={}) {
        var items by remember { mutableStateOf<List<RekVideo>?>(null) }
        var playing by remember { mutableStateOf(initialVideo) }
        LaunchedEffect(initialVideo) { if(initialVideo!=null)onInitialConsumed() }
        var confirmDelete by remember { mutableStateOf<RekVideo?>(null) }
        var cleaning by remember { mutableStateOf<RekVideo?>(null) }
        var filter by rememberSaveable { mutableIntStateOf(0) }
        LaunchedEffect(galleryVersion, s.galleryUri, s.video, s.active) {
            items = withContext(Dispatchers.IO) { GalleryRepo.list(this@RekActivity) }
        }
        PageHeading(t("Galeria", "Gallery"), t("Reviva seus melhores momentos.", "Relive your best moments."))
        items?.let { all ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatCard(t("Vídeos", "Videos"), all.size.toString(), Modifier.weight(1f))
                StatCard(t("Armazenamento", "Storage"), GalleryRepo.sizeLabel(all.sumOf { it.bytes.coerceAtLeast(0L) }), Modifier.weight(1f))
            }
        }
        Segmented(listOf(0 to t("Todos", "All"), 1 to t("No celular", "Device"), 2 to t("No app", "In app")), filter, true) { filter = it }
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED) {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Rek.Card).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(t("Vídeos de antes de reinstalar o app não aparecem sem permissão.", "Videos from before a reinstall need permission."), color = Rek.Sub, fontSize = 12.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { videoPermission.launch(Manifest.permission.READ_MEDIA_VIDEO) }) { Text(t("Permitir", "Allow"), color = Rek.Cyan) }
            }
        }
        val list = items?.filter { filter == 0 || filter == 1 && it.file == null || filter == 2 && it.file != null }
        when {
            list == null -> Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Rek.Cyan) }
            list.isEmpty() -> Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Rek.Card).padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (filter == 0) t("Nenhuma gravação ainda", "No recordings yet") else t("Nenhum vídeo neste filtro", "No videos in this filter"), fontFamily = Rek.Display, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                Text(if (filter == 0) t("Seus vídeos aparecem aqui depois de gravar.", "Your videos show up here after recording.") else t("Selecione Todos para ver a galeria completa.", "Select All to see the entire gallery."), color = Rek.Sub, fontSize = 14.sp, textAlign = TextAlign.Center)
            }
            else -> list.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { v -> VideoCard(v, Modifier.weight(1f)) { playing = v } }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
        playing?.let { v -> PlayerDialog(v, onClose = { playing = null }, onDelete = { confirmDelete = v },
            onClean = { cleaning = v }) }
        cleaning?.let { v -> MossCleanDialog(v, pt, onClose = { cleaning = null },
            onDone = { cleaning = null; playing = null; galleryVersion++ }) }
        confirmDelete?.let { v ->
            AlertDialog(onDismissRequest = { confirmDelete = null }, containerColor = Rek.Card, titleContentColor = Rek.Text, textContentColor = Rek.Text,
                title = { Text(t("Apagar vídeo?", "Delete video?"), fontFamily = Rek.Display, fontWeight = FontWeight.Bold) },
                text = { Text(t("O vídeo será removido do celular.", "The video will be removed from the phone.")) },
                confirmButton = { TextButton(onClick = { confirmDelete = null; playing = null; deleteVideo(v) }) { Text(t("Apagar", "Delete"), color = Rek.Red) } },
                dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(t("Cancelar", "Cancel"), color = Rek.Sub) } })
        }
    }

    @Composable private fun VideoCard(v: RekVideo, modifier: Modifier, onOpen: () -> Unit) {
        val thumb by produceState<android.graphics.Bitmap?>(null, v.uri) { value = withContext(Dispatchers.IO) { GalleryRepo.thumbnail(this@RekActivity, v) } }
        Column(modifier.clip(RoundedCornerShape(18.dp)).background(Rek.Card).border(1.dp, Rek.Line, RoundedCornerShape(18.dp))
            .clickable(onClickLabel = t("Assistir", "Play")) { onOpen() }) {
            Box(Modifier.fillMaxWidth().aspectRatio(1.12f).background(Rek.CardHigh), contentAlignment = Alignment.Center) {
                thumb?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
                    ?: Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Rek.Sub)
                Text(clock(v.durationMs / 1000), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xB3000000)).padding(horizontal = 6.dp, vertical = 2.dp))
                if (v.file != null) Text(t("só no app", "app only"), color = Rek.Amber, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xB3000000)).padding(horizontal = 6.dp, vertical = 2.dp))
            }
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Text(SimpleDateFormat(if (pt) "dd/MM · HH:mm" else "MMM d · HH:mm", Locale.getDefault()).format(Date(v.dateMs)), color = Rek.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(GalleryRepo.sizeLabel(v.bytes), color = Rek.Sub, fontSize = 12.sp)
            }
        }
    }

    @Composable private fun PlayerDialog(v: RekVideo, onClose: () -> Unit, onDelete: () -> Unit, onClean: () -> Unit) {
        Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            var view by remember { mutableStateOf<VideoView?>(null) }
            DisposableEffect(v.uri) { onDispose { runCatching { view?.stopPlayback() } } }
            Column(Modifier.fillMaxSize().background(Rek.Black)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onClose) { Text("✕", color = Rek.Text, fontSize = 20.sp) }
                    Text(SimpleDateFormat("dd/MM/yyyy · HH:mm", Locale.getDefault()).format(Date(v.dateMs)), color = Rek.Text, fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text(clock(v.durationMs / 1000), color = Rek.Sub, fontSize = 13.sp, modifier = Modifier.padding(end = 12.dp))
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    AndroidView(factory = { ctx ->
                        VideoView(ctx).apply {
                            val controller = MediaController(ctx); controller.setAnchorView(this); setMediaController(controller)
                            setVideoURI(v.uri); setOnPreparedListener { start() }
                            view = this
                        }
                    }, modifier = Modifier.fillMaxSize())
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ActionButton(t("Limpar ruído (IA)", "Clean noise (AI)"), Modifier.weight(1f), primary = true) { onClean() }
                }
                Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ActionButton(t("Compartilhar", "Share"), Modifier.weight(1f)) { if (v.file != null) share(v.file) else shareUri(v.uri) }
                    ActionButton(t("Abrir em…", "Open in…"), Modifier.weight(1f)) {
                        val u = if (v.file != null) FileProvider.getUriForFile(this@RekActivity, "${packageName}.files", v.file) else v.uri
                        open(u)
                    }
                    ActionButton(t("Apagar", "Delete"), Modifier.weight(0.8f)) { onDelete() }
                }
            }
        }
    }

    private fun deleteVideo(v: RekVideo) {
        if (v.file != null) { v.file.delete(); galleryVersion++; return }
        try { contentResolver.delete(v.uri, null, null); galleryVersion++ }
        catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= 30) runCatching {
                val pi = MediaStore.createDeleteRequest(contentResolver, listOf(v.uri))
                deleteRequest.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            }
        }
    }

    @Composable private fun DiagnosticTab(s: ProbeState) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Rek.Card).border(1.dp, Rek.Line, RoundedCornerShape(20.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionTitle(t("Estado do áudio", "Audio state"))
            listOf("Smart Mic" to (when {
                !s.active -> "AUTO"
                s.callBlocked -> t("Protegendo chamada", "Protecting call")
                s.inCall -> "Call"
                else -> "Solo"
            }),
                t("Microfone", "Microphone") to s.micStatus, t("Fonte ativa", "Active source") to s.micSource,
                "Shizuku" to (s.shizuku ?: when (ShizukuBridge.status.collectAsState().value) {
                    ShizukuBridge.Status.READY -> if (useShizuku) t("ligado", "on") else t("pronto, não usado", "ready, not used")
                    ShizukuBridge.Status.NEEDS_PERMISSION -> t("falta permissão", "needs permission")
                    ShizukuBridge.Status.DENIED -> t("negado", "denied")
                    ShizukuBridge.Status.UNSUPPORTED -> t("atualizar", "update")
                    ShizukuBridge.Status.NOT_RUNNING -> t("desligado", "off")
                }),
                t("Rota", "Route") to s.route, t("Modo de áudio", "Audio mode") to s.audioMode,
                t("Silenciado pelo Android", "Silenced by Android") to when (s.silenced) { true -> t("sim", "yes"); false -> t("não", "no"); null -> "—" },
                t("Áudio interno", "Internal audio") to s.playbackStatus,
                t("Reinícios / proteções", "Restarts / guards") to "${s.micRestarts} / ${s.guardYields}",
                t("Lacunas preenchidas", "Gaps filled") to "${s.micPaddedMs} ms").forEach { (k, v) ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                    Text(k, color = Rek.Sub, fontSize = 13.sp, lineHeight = 17.sp, modifier = Modifier.weight(1f))
                    Text(v, color = Rek.Text, fontSize = 13.sp, lineHeight = 17.sp, textAlign = TextAlign.End, modifier = Modifier.weight(1.3f))
                }
            }
            val history=remember(s.report){DiagnosticHistory.read(this@RekActivity)}
            val latest=s.report?:history.firstOrNull()?.report
            fun shareReport(report:String){
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,report),"REK"))
            }
            fun copyReport(report:String){
                val clipboard=getSystemService(android.content.ClipboardManager::class.java)
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("REK diagnostic",report))
                android.widget.Toast.makeText(this@RekActivity,t("Relatório copiado","Report copied"),android.widget.Toast.LENGTH_SHORT).show()
            }
            if(latest!=null){
                ActionButton(t("Enviar relatório da call","Share call report"),Modifier.fillMaxWidth(),primary=true){shareReport(latest)}
                ActionButton(t("Copiar relatório","Copy report"),Modifier.fillMaxWidth()){copyReport(latest)}
            }else Text(t("O relatório aparece aqui depois de uma gravação.","The report appears here after a recording."),color=Rek.Sub,fontSize=13.sp)
            if(history.isNotEmpty()){
                var expanded by remember { mutableStateOf(false) }
                TextButton(onClick={expanded=!expanded}){Text(t("Histórico de diagnósticos","Diagnostic history")+" (${history.size})",color=Rek.Accent)}
                if(expanded)history.forEach{entry->
                    Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(entry.timeMs)),color=Rek.Sub,fontSize=12.sp)
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        ActionButton(t("Copiar","Copy"),Modifier.weight(1f)){copyReport(entry.report)}
                        ActionButton(t("Enviar","Share"),Modifier.weight(1f)){shareReport(entry.report)}
                    }
                }
            }
        }
        Text("REK ${versionName()} · " + t("Avise os participantes antes de gravar uma call.", "Tell participants before recording a call."),
            color = Rek.Sub, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
    }

    private fun versionName() = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"

    @Composable private fun Result(s: ProbeState) {
        if (s.active || (s.video == null && s.galleryUri == null && s.raw == null && s.internal == null)) return
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Rek.Card).border(1.dp, Rek.Blue.copy(alpha = 0.55f), RoundedCornerShape(20.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionTitle(t("Última gravação", "Last recording"))
            Text("${clock(s.seconds)} · " + friendlyMessage(s.message), color = Rek.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            if (s.video != null || s.galleryUri != null) {
                val video = s.video
                when {
                    s.galleryUri != null -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Badge(t("Salvo na galeria ✓", "Saved to gallery ✓"), Rek.Green)
                        Text(t("Filmes › REK", "Movies › REK"), color = Rek.Sub, fontSize = 12.sp)
                    }
                    s.galleryStatus?.startsWith("failed") == true -> Text(t("Falha ao salvar na galeria: ", "Gallery save failed: ") + s.galleryStatus, color = Rek.Red, fontSize = 12.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (s.galleryUri == null && video != null) ActionButton(if (gallerySaving) t("Salvando…", "Saving…") else t("Salvar na galeria", "Save to gallery"), Modifier.weight(1f), primary = true, enabled = !gallerySaving) { saveToGallery(video) }
                    else if (s.galleryUri != null) ActionButton(t("Abrir vídeo", "Open video"), Modifier.weight(1f), primary = true) { open(Uri.parse(s.galleryUri)) }
                    ActionButton(t("Compartilhar", "Share"), Modifier.weight(1f)) { s.galleryUri?.let { shareUri(Uri.parse(it)) } ?: video?.let { share(it) } }
                }
            }
            Drawer("files", t("Faixas separadas", "Separate tracks"), t("Voz original, voz tratada e áudio interno (WAV)", "Original voice, processed voice and internal audio (WAV)")) {
                s.treated?.let { ActionButton(t("Voz tratada", "Processed voice"), Modifier.fillMaxWidth()) { share(it) } }
                s.raw?.let { ActionButton(t("Voz original", "Original voice"), Modifier.fillMaxWidth()) { share(it) } }
                s.internal?.let { ActionButton(t("Áudio interno", "Internal audio"), Modifier.fillMaxWidth()) { share(it) } }
            }
            TextButton(onClick = { s.raw?.delete(); s.treated?.delete(); s.video?.delete(); s.internal?.delete(); MicService.state.value = ProbeState() }) {
                Text(t("Apagar arquivos do app (a cópia da galeria fica)", "Delete app files (gallery copy stays)"), color = Rek.Sub, fontSize = 13.sp)
            }
        }
    }

    /** Shizuku (main path) and REK Control (fallback) in one place, with short texts. */
    @Composable private fun CallDrawer(s: ProbeState) {
        val status by ShizukuBridge.status.collectAsState()
        val ready = status == ShizukuBridge.Status.READY
        val badge = when (status) {
            ShizukuBridge.Status.READY -> (if (useShizuku) t("ligado", "on") else t("pronto", "ready")) to Rek.Green
            ShizukuBridge.Status.NEEDS_PERMISSION -> t("permitir", "allow") to Rek.Amber
            ShizukuBridge.Status.DENIED -> t("negado", "denied") to Rek.Red
            ShizukuBridge.Status.UNSUPPORTED -> t("atualizar", "update") to Rek.Amber
            ShizukuBridge.Status.NOT_RUNNING -> t("desligado", "off") to Rek.Sub
        }
        Drawer("call", "Smart Mic · Shizuku", t("Voice chat de jogos e chamadas","Game voice chat and calls"), badge = badge) {
            Text(t("O REK tenta gravar sua voz junto com o jogo quando permitido pelo Android. Em caso de conflito, libera seu microfone para a conversa.","REK attempts to capture your voice alongside the game when Android allows it. If access conflicts, it releases the microphone for the conversation."),color=Rek.Sub,fontSize=12.sp)
            when (status) {
                ShizukuBridge.Status.READY -> Toggle(t("Usar Shizuku nas gravações", "Use Shizuku for recordings"),
                    t("Tenta compartilhar a captura com autorização de depuração; não garante acesso a toda call", "Attempts shared capture with debugging authorization; not all calls are accessible"), useShizuku, !s.active) { useShizuku = it }
                ShizukuBridge.Status.NEEDS_PERMISSION -> ActionButton(t("Permitir o REK no Shizuku", "Allow REK in Shizuku"), Modifier.fillMaxWidth(), primary = true) { ShizukuBridge.requestPermission() }
                ShizukuBridge.Status.DENIED -> Text(t("Permissão negada. No Shizuku, abra Apps autorizados e ative o REK.", "Permission denied. In Shizuku, open Authorized apps and enable REK."), color = Rek.Red, fontSize = 13.sp)
                ShizukuBridge.Status.UNSUPPORTED -> Text(t("Atualize o Shizuku (versão 13 ou mais nova).", "Update Shizuku (version 13 or newer)."), color = Rek.Amber, fontSize = 13.sp)
                ShizukuBridge.Status.NOT_RUNNING -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionTitle(t("Como ligar", "How to start"))
                    listOf(t("Instale o Shizuku pela Play Store.", "Install Shizuku from the Play Store."),
                        t("Ative as Opções do desenvolvedor (toque 7x em Número de compilação).", "Enable Developer options (tap Build number 7 times)."),
                        t("No Shizuku, pareie pela Depuração sem fio (precisa de Wi-Fi).", "In Shizuku, pair via Wireless debugging (Wi-Fi needed)."),
                        t("Toque em Iniciar e volte ao REK.", "Tap Start and come back to REK.")).forEachIndexed { i, step ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("${i + 1}", color = Rek.Cyan, fontFamily = Rek.Display, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Text(step, color = Rek.Text, fontSize = 14.sp)
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionButton(t("Abrir Shizuku", "Open Shizuku"), Modifier.weight(1f)) { openShizuku() }
                ActionButton(t("Verificar", "Check"), Modifier.weight(1f)) { ShizukuBridge.refresh() }
            }
            if (ready) Text(t("Avise todos na call antes de gravar.", "Tell everyone on the call before recording."), color = Rek.Amber, fontSize = 12.sp)
            SectionTitle(t("Compatibilidade avançada", "Advanced compatibility"))
            Toggle(t("Smart Mic híbrido (experimental)", "Hybrid Smart Mic (experimental)"),
                t("Usa o microfone do próprio REK e o Shizuku só para áudio interno. Desligado, mantém a captura da 3.2.", "Uses REK microphone and Shizuku for internal audio only. Off keeps 3.2 capture."),
                hybridMic, !s.active) { hybridMic = it }
            if(hybridMic) Text(t("Requer microfone, áudio interno, Shizuku autorizado, REK Control conectado e painel flutuante visível. Se não estiverem prontos, usa o caminho normal. Em conflito, a chamada tem prioridade. Não garante compartilhamento em todos os jogos.", "Requires mic, internal audio, authorized Shizuku, connected REK Control and visible floating controls. If not ready, uses the normal path. In conflicts, the call takes priority. Sharing is not guaranteed in every game."),color=Rek.Amber,fontSize=12.sp)
            SectionTitle(t("REK Control", "REK Control"))
            Toggle("REK Control", t("Acessibilidade: painel flutuante e, em alguns celulares, sua voz na call", "Accessibility: floating panel and, on some phones, your voice in calls"),
                accessibilityEnabled, !s.active) { if (accessibilityEnabled) startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) else accessibilityConsent = true }
            if (!accessibilityEnabled) TextButton(onClick = { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }, enabled = !s.active) {
                Text(t("Opção bloqueada? Informações do app › ⋮ › Permitir configurações restritas", "Greyed out? App info › ⋮ › Allow restricted settings"), color = Rek.Sky, fontSize = 12.sp)
            }
        }
    }

    private fun openShizuku() {
        val launch = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
        runCatching { startActivity(launch ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=moe.shizuku.privileged.api"))) }
    }

    @Composable private fun VideoDrawer(s: ProbeState) {
        val orientationLabel = when (videoOrientation) {
            "PORTRAIT" -> t("Retrato", "Portrait")
            "LANDSCAPE" -> t("Paisagem", "Landscape")
            else -> t("Auto", "Auto")
        }
        Drawer("video", t("Vídeo", "Video"), "$orientationLabel · ${resolution}p · $fps FPS · $codec · $bitrate Mbps") {
            SectionTitle(t("Orientação da gravação", "Recording orientation"))
            Segmented(listOf("AUTO" to t("Auto", "Auto"), "PORTRAIT" to t("Retrato", "Portrait"), "LANDSCAPE" to t("Paisagem", "Landscape")),
                videoOrientation, !s.active && !s.finalizing) { videoOrientation = it }
            Text(when (videoOrientation) {
                "PORTRAIT" -> t("Vídeo sempre vertical. Conteúdo horizontal pode ter faixas; não gira a tela do jogo.", "Always a portrait video. Landscape content may have bars; does not rotate the game.")
                "LANDSCAPE" -> t("Vídeo sempre horizontal. Conteúdo vertical pode ter faixas; não gira a tela do jogo.", "Always a landscape video. Portrait content may have bars; does not rotate the game.")
                else -> t("Segue a tela. Ao girar, salva um novo trecho em resolução nativa, sem esticar a imagem. Os trechos ficam separados na galeria.", "Follows the display. Rotation saves a new native-resolution clip without stretching. Clips remain separate in the gallery.")
            }, color = Rek.Sub, fontSize = 12.sp)
            SectionTitle(t("Resolução", "Resolution"))
            Segmented(listOf(480 to "480p", 720 to "720p", 1080 to "1080p", 1440 to "1440p"), resolution, !s.active) { resolution = it }
            SectionTitle(t("Quadros por segundo", "Frame rate"))
            Segmented(listOf(24 to "24", 30 to "30", 60 to "60"), fps, !s.active) { fps = it }
            SectionTitle("Codec")
            Segmented(listOf("H264" to "H.264", "H265" to "H.265"), codec, !s.active) { codec = it }
            Level(t("Qualidade (bitrate)", "Quality (bitrate)"), "$bitrate Mbps", bitrate.toFloat(), 2f..24f, !s.active, steps = 21,
                hint = t("Mais alto = vídeo mais nítido e arquivo maior.", "Higher = sharper video and bigger file.")) { bitrate = it.toInt() }
        }
    }

    @Composable private fun MixDrawer(s: ProbeState, initiallyOpen: Boolean = false) {
        fun pct(v: Float) = "${(v * 100).toInt()}%"
        Drawer("mix", t("Volumes", "Volumes"), (if (autoBalance) t("Auto · ", "Auto · ") else "") + t("Voz ", "Voice ") + pct(voiceMix) + " · Call " + pct(callMix) + t(" · Jogo ", " · Game ") + pct(gameMix) + " · " + t("Destaque ", "Priority ") + "${duck.toInt()} dB", initiallyOpen = initiallyOpen) {
            Toggle(t("Equilibrar voz e call automaticamente", "Balance voice and call automatically"),
                t("Mede os dois volumes no fim e deixa sua voz um pouco acima da call", "Measures both levels at the end and puts your voice slightly above the call"), autoBalance) { autoBalance = it; MicService.autoBalance = it }
            Text(t("Controle de volume", "Volume control"), color = Rek.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Segmented(listOf("BASIC" to t("Básico", "Basic"), "MIX" to "Mix", "ADVANCED" to t("Avançado", "Advanced")), controlMode, playbackEnabled) {
                controlMode = it; MicService.controlMode = it
                MicService.followMediaVolume = it != "MIX"; MicService.followCallVolume = it != "MIX"
            }
            Text(when (controlMode) {
                "BASIC" -> t("Controle em mídia do celular: botões de volume controlam a gravação — mídia = jogo, volume da chamada = amigos (com call separada pelo Shizuku). Mixer some/desativa. Sem separação, jogo+call seguem a mídia juntos. Volume do início é a referência; zero silencia o canal.",
                    "Phone media control: volume buttons control the recording — media = game, call volume = friends (split call). Mixer hidden/disabled.")
                "ADVANCED" -> t("Mídia + chamada + mixer juntos: botões do celular e sliders multiplicam. Sem separação, jogo+call seguem a mídia juntos.",
                    "Media + call + mixer together: phone buttons and sliders multiply.")
                else -> t("Só o mixer: sliders controlam tudo, botões do celular não afetam a gravação.",
                    "Mixer only: sliders control everything, phone buttons do not affect the recording.")
            }, color = Rek.Sub, fontSize = 12.sp)
            if (controlMode != "BASIC") {
            Level(t("Sua voz", "Your voice"), pct(voiceMix), voiceMix, 0f..1.5f, hint = if (autoBalance) t("Ajuste fino por cima do equilíbrio automático.", "Fine-tune on top of automatic balance.") else null) { voiceMix = it; MicService.voiceLevel = it }
            Level(t("Call (amigos)", "Call (friends)"), pct(callMix), callMix, 0f..1.5f, enabled = playbackEnabled,
                hint = t("Vale quando o Shizuku separa a call do jogo. Sem Shizuku, a call não é capturada separada e entra junto no volume do Jogo.",
                    "Applies when Shizuku captures the call separately from the game. Without Shizuku the call is not captured separately and follows the Game volume.")) { callMix = it; MicService.callLevel = it }
            Level(t("Jogo", "Game"), pct(gameMix), gameMix, 0f..1.5f, enabled = playbackEnabled,
                hint = t("Sem Shizuku, este volume vale para jogo e call juntos.", "Without Shizuku, this volume covers game and call together.")) { gameMix = it; MicService.gameLevel = it }
            Level(t("Volume geral da gravação", "Recording master volume"), pct(masterMix), masterMix, 0f..1.5f) { masterMix = it; MicService.masterLevel = it }
            }
            Level(t("Destaque da sua voz", "Voice priority"), if (duck < 0.5f) t("desligado", "off") else "-${duck.toInt()} dB", duck, 0f..12f, steps = 11,
                hint = t("Abaixa jogo e call enquanto você fala (só na gravação).", "Lowers game and call while you talk (recording only).")) { duck = it; MicService.duckDb = it }
            Text(t("Dá para mudar durante a gravação; vale para o vídeo final.", "Can be changed while recording; applies to the final video."), color = Rek.Sub, fontSize = 12.sp)
        }
    }

    @Composable private fun VoiceDrawer(s: ProbeState) {
        Drawer("voice", t("Microfone", "Microphone"), "Smart Mic · " + model + " · " + source) {
            Text(t("Escolha como captar e limpar sua voz.","Choose how to capture and clean your voice."),color=Rek.Sub,fontSize=12.sp)
            SectionTitle("Smart Mic")
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Badge("AUTO",Rek.Accent)
                Text(when {
                    !s.active -> t("Prioridade automática", "Automatic priority")
                    s.callBlocked -> t("Protegendo chamada", "Protecting call")
                    s.inCall -> "Call"
                    else -> "Solo"
                }, color = Rek.Text, fontSize = 13.sp)
            }
            Text(t("Alterna automaticamente entre gravação solo e comunicação em jogos e apps, sem reiniciar o vídeo. Com Shizuku autorizado, tenta compartilhar a entrada quando o Android permite.",
                "Automatically adapts between solo recording and communication in games and apps without restarting the video. With authorized Shizuku, tries to share input when Android permits it."),color=Rek.Sub,fontSize=12.sp)
            Text(t("Se houver disputa, a gravação pode ficar temporariamente sem sua voz. O jogo continua com prioridade. Se o chat ainda não abrir, desligue Microfone em O que gravar antes de iniciar; o áudio interno continua disponível.","If microphone access conflicts, your recorded voice may temporarily be missing. Game voice chat has priority. If chat still fails to open, turn off Microphone in What to record before starting; internal audio remains available."),color=Rek.Sub,fontSize=12.sp)
            SectionTitle(t("Fonte do microfone", "Microphone source"))
            SelectBox(listOf(
                "MIC" to t("MIC — Microfone (recomendado)", "MIC — Microphone (recommended)"),
                "DEFAULT" to t("Padrão — Padrão do Android", "Default — Android default"),
                "VOICE_RECOGNITION" to t("VR — Reconhecimento de voz", "VR — Voice recognition"),
                "UNPROCESSED" to t("RAW — Sem processamento", "RAW — Unprocessed"),
                "CAMCORDER" to t("CAM — Câmera", "CAM — Camcorder"),
                "VOICE_COMMUNICATION" to t("CALL — Chamada", "CALL — Voice communication")), source, !s.active) { source = it }
            Level(t("Sensibilidade do mic", "Mic sensitivity"), "+${gain.toInt()} dB", gain, 0f..30f) { gain = it; MicService.liveGain = it }
            Toggle(t("Ganho automático", "Automatic gain"), t("Equilibra fala baixa e alta.", "Evens out quiet and loud speech."), agc, !s.active) { agc = it }
            SectionTitle(t("Redução de ruído (IA)", "Noise reduction (AI)"))
            Segmented(listOf("Off" to t("Desligado", "Off"), "DF3" to "DeepFilter", "GTCRN" to "GTCRN"), model, !s.active) { model = it }
            if (model != "Off") Level(t("Força da redução", "Reduction strength"), "${denoiseIntensity.toInt()}%", denoiseIntensity, 0f..100f) { denoiseIntensity = it; MicService.denoiseIntensity = it }
            SectionTitle(t("Gate de ruído", "Noise gate"))
            Segmented(listOf("OFF" to t("Desligado", "Off"), "LIGHT" to t("Leve", "Light"), "STANDARD" to t("Padrão", "Standard"), "STRONG" to t("Forte", "Strong")), gateMode, true) { gateMode = it; MicService.gateMode = it }
            Toggle(t("Ouvir minha voz", "Hear my voice"), t("Monitoramento da voz processada. Use fone.", "Processed-voice monitoring. Use headphones."),
                monitorEnabled) { monitorEnabled = it; MicService.monitorEnabled = it }
            if (monitorEnabled) Level(t("Volume do monitoramento", "Monitor volume"), "${(monitorVolume * 100).toInt()}%", monitorVolume, 0f..1f) { monitorVolume = it; MicService.monitorVolume = it }
            MossModelSection(pt)
        }
    }

    @Composable private fun SaveDrawer(s: ProbeState) {
        Drawer("save", t("Salvar e painel", "Saving & panel"), (if (autoGallery) t("Galeria automática", "Auto gallery") else t("Só no app", "App only")) + " · " + (if (floating) t("painel ligado", "panel on") else t("painel desligado", "panel off"))) {
            Toggle(t("Salvar na galeria automaticamente", "Save to gallery automatically"), t("Vídeo final com voz + jogo em Filmes › REK", "Final video with voice + game in Movies › REK"), autoGallery, !s.active) { autoGallery = it }
            Toggle(t("Painel flutuante", "Floating panel"), t("Cronômetro, pausar, mutar e parar por cima do jogo", "Timer, pause, mute and stop over your game"), floating, !s.active) { toggleFloating(it) }
            Toggle(t("Começar invisível", "Start invisible"), t("O painel fica transparente e não aparece no vídeo. Toque onde ele está para mostrar; toque de novo para abrir.",
                "The panel is transparent and not in the video. Tap where it is to show it; tap again to open."), floatingHidden, !s.active && floating) { floatingHidden = it }
        }
    }

    @Composable private fun ConsentDialog() {
        AlertDialog(onDismissRequest = { accessibilityConsent = false }, containerColor = Rek.Card, titleContentColor = Rek.Text, textContentColor = Rek.Text,
            title = { Text("REK Control", fontFamily = Rek.Display, fontWeight = FontWeight.Bold) },
            text = { Text(t("O REK Control recebe apenas o acionamento do botão de acessibilidade (pausar/continuar) e exibe os controles flutuantes do próprio REK. Não lê janelas, mensagens ou teclas, não executa gestos, não inicia gravações e não coleta nem compartilha dados pela API de acessibilidade. Com ele ativo, o Android aplica ao REK as regras de microfone de serviços de acessibilidade, o que pode permitir gravar a sua própria voz durante chamadas. Isso não libera o áudio dos outros participantes. Avise quem estiver na chamada antes de gravar. Você pode desativá-lo a qualquer momento.",
                "REK Control only receives accessibility-button presses (pause/resume) and shows REK's own floating controls. It does not read windows, messages or keys, perform gestures, start recordings, or collect/share data through the accessibility API. While enabled, Android applies accessibility-service microphone rules to REK, which may allow recording your own voice during calls. It does not unlock other participants' audio. Tell people on the call before recording. You can disable it at any time.")) },
            confirmButton = { TextButton(onClick = { accessibilityConsent = false; startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text(t("Concordo · abrir configurações", "Agree · open settings"), color = Rek.Cyan) } },
            dismissButton = { TextButton(onClick = { accessibilityConsent = false }) { Text(t("Cancelar", "Cancel"), color = Rek.Sub) } })
    }

    private fun friendlyMessage(m: String) = when {
        m.startsWith("Saved (3-hour") -> t("limite de 3 horas", "3-hour limit")
        m.startsWith("Saved (storage") -> t("parou: armazenamento quase cheio", "stopped: storage almost full")
        m == "Saved" -> t("salvo", "saved")
        m.startsWith("Audio mux failed") -> t("vídeo salvo sem áudio (falha na mixagem)", "video saved without audio (mix failed)")
        m.startsWith("Video saved without audio") -> t("vídeo salvo sem áudio", "video saved without audio")
        else -> m
    }

    private fun toggleFloating(enabled: Boolean) {
        floating = enabled
        if (enabled && !accessibilityEnabled && !Settings.canDrawOverlays(this))
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }
    private fun saveToGallery(video: File) {
        if (gallerySaving) return
        gallerySaving = true
        thread(name = "REK gallery") {
            val result = runCatching { GalleryExport.saveVideo(this, video).toString() }
            runOnUiThread {
                gallerySaving = false
                MicService.state.value = MicService.state.value.copy(galleryUri = result.getOrNull(),
                    galleryStatus = if (result.isSuccess) "saved" else "failed: " + (result.exceptionOrNull()?.javaClass?.simpleName ?: "?"))
            }
        }
    }
    private fun open(uri: Uri) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
    }
    private fun requestPermissionsForTest() {
        if (MicService.state.value.active || MicService.state.value.finalizing) return
        permissionError = ""
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else requestMic()
    }
    private fun requestMic() {
        if ((!micEnabled && screen && !playbackEnabled) || ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin()
        else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }
    private fun begin() {
        if (screen) projectionPermission.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
        else launchCapture(null)
    }
    private fun launchCapture(data: Intent?) {
        if (MicService.state.value.active || MicService.state.value.finalizing) return
        saveSettings()
        try {
            ContextCompat.startForegroundService(this, Intent(this, MicService::class.java).setAction(MicService.START)
                .putExtra("projection", data).putExtra("gain", gain).putExtra("agc", agc).putExtra("model", model).putExtra("source", source)
                .putExtra("gateMode", gateMode).putExtra("denoiseIntensity", denoiseIntensity).putExtra("monitorEnabled", monitorEnabled).putExtra("monitorVolume", monitorVolume).putExtra("micEnabled", micEnabled).putExtra("floating", floating && (RekControlAccessibilityService.instance != null || Settings.canDrawOverlays(this)))
                .putExtra("codec", codec).putExtra("resolution", resolution).putExtra("fps", fps).putExtra("bitrate", bitrate).putExtra("autoRotate", videoOrientation == "AUTO").putExtra("videoOrientation", videoOrientation)
                .putExtra("playbackEnabled", playbackEnabled).putExtra("voiceMix", voiceMix).putExtra("callMix", callMix).putExtra("gameMix", gameMix)
                .putExtra("masterMix", masterMix).putExtra("duck", duck).putExtra("autoBalance", autoBalance).putExtra("controlMode", controlMode).putExtra("echoReduce", echoReduce).putExtra("micNoFx", micNoFx).putExtra("micPriority", micPriority).putExtra("autoGallery", autoGallery).putExtra("floatingHidden", floatingHidden)
                .putExtra("hybridMic", hybridMic)
                .putExtra("shizuku", useShizuku && ShizukuBridge.refresh() == ShizukuBridge.Status.READY)
                .putExtra("shizukuWanted", useShizuku).putExtra("shizukuStatus", ShizukuBridge.status.value.name))
        } catch (e: Exception) { permissionError = e.javaClass.simpleName }
    }
    fun shareUri(uri: Uri) {
        runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/mp4")
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "REK")) }
    }
    private fun share(file: File) {
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(this, "${packageName}.files", file)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(if (file.extension == "mp4") "video/mp4" else "audio/wav")
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "REK"))
    }
}
