package com.poise.android.rek

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.view.Surface
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

/** Foreground Companion workspace; selected host sessions transfer to the live service. */
internal class CompanionWorkspace {
    var host by mutableStateOf<CompanionHost?>(null)
        private set
    var client by mutableStateOf<CompanionClient?>(null)
        private set

    fun host(address: String) {
        close()
        host = CompanionHost(address).also { it.start() }
    }

    fun join(invite: CompanionInvite,name: String) {
        close()
        client = CompanionClient(invite,name).also { it.start() }
    }

    fun detachHostForLive(cameraId: String?,programId: String?): CompanionLiveLease? {
        val current = host ?: return null
        val selection = current.sealForLive(cameraId,programId) ?: return null
        host = null
        client?.close(); client = null
        return CompanionLiveLease(current,selection.camera,selection.program)
    }

    fun close() {
        host?.close(); host = null
        client?.close(); client = null
    }
}

@Composable
internal fun CompanionPanel(workspace: CompanionWorkspace, enabled: Boolean, t: (String,String) -> String, visible: Boolean = true) {
    var expanded by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf("host") }
    var addresses by remember { mutableStateOf(emptyList<CompanionAddress>()) }
    var selected by remember { mutableStateOf("") }
    var invite by remember { mutableStateOf("") }
    var deviceName by remember { mutableStateOf("Companion") }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var cameraPermission by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val cameraPermissionRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        cameraPermission = it
    }
    var scanError by remember { mutableStateOf(false) }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        cameraPermission = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val scanned = result.contents
        if (scanned != null) {
            val parsed = CompanionInvite.parse(scanned)
            scanError = parsed == null
            if (parsed != null) {
                // Fill the private field only; never connect automatically or open a URL.
                invite = parsed.encode()
                parsed.secret.fill(0)
            }
        }
    }
    var cameraFront by remember { mutableStateOf(true) }
    var cameraMirror by remember { mutableStateOf(true) }
    var broadcastConsent by remember { mutableStateOf(false) }
    var selectedPreview by remember { mutableStateOf<String?>(null) }
    val host = workspace.host
    val client = workspace.client
    val running = host != null || client != null

    LaunchedEffect(expanded,enabled) {
        if (expanded && enabled) {
            addresses = CompanionNetworks.addresses()
            if (addresses.none { it.ip == selected }) selected = addresses.firstOrNull()?.ip.orEmpty()
        }
        if (!enabled) workspace.close()
    }
    DisposableEffect(workspace) { onDispose { workspace.close() } }
    if (!visible) return

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Rek.Card)
        .border(1.dp,Rek.Line,RoundedCornerShape(20.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("REK Companion",color = Rek.Text,fontSize = 20.sp,fontWeight = FontWeight.Bold)
            Badge("BETA",Rek.Accent)
        }
        Text(t("Pareamento local entre celulares, com criptografia e aprovação do host.",
            "Local pairing between phones with encryption and host approval."),color = Rek.Sub,fontSize = 13.sp)
        if (!enabled) Text(t("Configure o pareamento antes da live. A câmera selecionada será mantida pelo serviço de transmissão.",
            "Pair before streaming. The selected camera is kept by the broadcast service."),color = Rek.Amber,fontSize = 12.sp)
        ActionButton(if (expanded) t("Fechar painel", "Close panel") else t("Abrir Companion","Open Companion"),
            Modifier.fillMaxWidth(),enabled = enabled || expanded) {
            expanded = !expanded
            if (!expanded) { workspace.close(); invite = "" }
        }
        if (expanded && enabled) {
            Segmented(listOf("host" to t("Principal","Host"),"client" to t("Companion","Companion")),
                mode,!running) { mode = it }
            Text(t("Conecte os aparelhos à mesma rede Wi-Fi ou hotspot. Mantenha os painéis abertos. Autorize a câmera no host e selecione-a no Live Studio. O monitor do programa pode ser autorizado pelo host no Live Studio. Chat ainda não disponível.",
                "Connect the devices to the same Wi-Fi or hotspot. Keep both panels open. Authorize the camera on the host and select it in Live Studio. Program monitor can be authorized by the host in Live Studio. Chat is not yet available."),
                color = Rek.Sub,fontSize = 12.sp)
            if (mode == "host") {
                if (host == null) {
                    if (addresses.isEmpty()) Text(t("Nenhum endereço local disponível.","No local address available."),
                        color = Rek.Amber,fontSize = 12.sp)
                    else SelectBox(addresses.map { it.ip to (it.ip + " · " + it.network) },selected,true) { selected = it }
                    ActionButton(t("Atualizar redes","Refresh networks"),Modifier.fillMaxWidth()) {
                        addresses = CompanionNetworks.addresses()
                        if (addresses.none { it.ip == selected }) selected = addresses.firstOrNull()?.ip.orEmpty()
                    }
                    ActionButton(t("Abrir sessão segura","Open secure session"),Modifier.fillMaxWidth(),
                        enabled = selected.isNotBlank(),primary = true) { workspace.host(selected) }
                } else {
                    val state by host.state.collectAsState()
                    var now by remember(host) { mutableStateOf(SystemClock.elapsedRealtime()) }
                    LaunchedEffect(host) { while (true) { delay(500); now = SystemClock.elapsedRealtime() } }
                    Text(when(state.phase) {
                        "ready" -> t("Sessão segura aberta","Secure session open")
                        "error" -> t("Falha ao abrir sessão","Unable to open session")
                        "closed" -> t("Sessão encerrada","Session closed")
                        else -> t("Preparando conexão…","Preparing connection…")
                    },color = if (state.phase == "ready") Rek.Green else if (state.phase == "error") Rek.Amber else Rek.Sub,
                        fontSize = 13.sp)
                    val code = state.invite
                    if (code != null && state.expiresAt > now) {
                        val seconds = ((state.expiresAt-now+999)/1000).coerceAtLeast(0)
                        Text(t("Convite de uso único · ","One-use invite · ") + seconds + " s",
                            color = Rek.Accent,fontSize = 12.sp)
                        Text(t("Mostre o QR ou transfira o convite apenas para o aparelho que deseja autorizar.",
                            "Show the QR or transfer the invite only to the device you intend to authorize."),
                            color = Rek.Sub,fontSize = 12.sp)
                        CompanionInviteQr(code,seconds,t)
                        ActionButton(t("Copiar convite privado","Copy private invitation"),Modifier.fillMaxWidth()) {
                            clipboard.setText(AnnotatedString(code.encode()))
                        }
                    }
                    if (state.phase == "ready") ActionButton(t("Gerar novo convite","New invitation"),Modifier.fillMaxWidth()) { host.newInvite() }
                    SectionTitle(t("Dispositivos","Devices"))
                    if (state.peers.isEmpty()) Text(t("Nenhum dispositivo conectado.","No connected devices."),
                        color = Rek.Sub,fontSize = 12.sp)
                    state.peers.forEach { peer ->
                        key(peer.id) {
                            Column(Modifier.fillMaxWidth().background(Rek.CardHigh,RoundedCornerShape(12.dp)).padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(peer.name,color = Rek.Text,fontWeight = FontWeight.Medium)
                                Text(peer.address + " · " + if (peer.status == "pending")
                                    t("Aguardando aprovação","Awaiting approval") else t("Conectado","Connected"),
                                    color = Rek.Sub,fontSize = 12.sp)
                                if (peer.status == "pending") Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ActionButton(t("Aprovar","Approve"),Modifier.weight(1f),primary = true) { host.approve(peer.id,true) }
                                    ActionButton(t("Recusar","Deny"),Modifier.weight(1f)) { host.approve(peer.id,false) }
                                } else {
                                    Toggle(t("Autorizar câmera remota","Allow remote camera"),
                                        t("O outro aparelho precisa iniciar a própria câmera.","The other phone must start its own camera."),
                                        peer.cameraAllowed,true) {
                                        host.allowCamera(peer.id,it)
                                        if (!it && selectedPreview == peer.id) selectedPreview = null
                                        if (it) selectedPreview = peer.id
                                    }
                                    if (peer.cameraAllowed) ActionButton(
                                        if (selectedPreview == peer.id) t("Fechar prévia","Close preview") else t("Ver câmera","View camera"),
                                        Modifier.fillMaxWidth()) {
                                        selectedPreview = if (selectedPreview == peer.id) null else peer.id
                                    }
                                    ActionButton(t("Revogar conexão","Revoke connection"),Modifier.fillMaxWidth()) {
                                        if (selectedPreview == peer.id) selectedPreview = null
                                        host.revoke(peer.id)
                                    }
                                }
                            }
                        }
                    }
                    val previewPeer = state.peers.firstOrNull { it.id == selectedPreview && it.status == "connected" && it.cameraAllowed }
                    if (previewPeer != null) key(previewPeer.id) {
                        CompanionCameraPreview(host,previewPeer.id,previewPeer.name,t)
                    }
                    ActionButton(t("Encerrar sessão","Close session"),Modifier.fillMaxWidth()) { workspace.close(); selectedPreview = null }
                }
            } else {
                if (client == null) {
                    if (!cameraPermission) {
                        Text(t("Para usar a câmera, conceda a permissão antes de se conectar. O pareamento não exige câmera.",
                            "For camera use, grant permission before connecting. Pairing does not require a camera."),color = Rek.Sub,fontSize = 12.sp)
                        ActionButton(t("Autorizar câmera (opcional)","Allow camera (optional)"),Modifier.fillMaxWidth()) {
                            cameraPermissionRequest.launch(Manifest.permission.CAMERA)
                        }
                    }
                    OutlinedTextField(value = deviceName,onValueChange = { deviceName = it.take(48) },
                        label = { Text(t("Nome do dispositivo","Device name")) },singleLine = true,
                        modifier = Modifier.fillMaxWidth())
                    ActionButton(t("Escanear QR Code","Scan QR Code"),Modifier.fillMaxWidth(),primary = true) {
                        scanError = false
                        try {
                            scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                .setPrompt(t("Aponte para o QR privado do REK Companion","Scan the private REK Companion QR"))
                                .setBeepEnabled(false).setBarcodeImageEnabled(false).setOrientationLocked(false))
                        } catch (_: Exception) { scanError = true }
                    }
                    if (scanError) Text(t("QR inválido ou leitor indisponível. Você também pode colar o convite.",
                        "Invalid QR or scanner unavailable. You can also paste the invitation."),
                        color = Rek.Amber,fontSize = 12.sp)
                    OutlinedTextField(value = invite,onValueChange = { invite = it.take(160); scanError = false },
                        label = { Text(t("Convite privado","Private invitation")) },
                        placeholder = { Text("rek1:…") },singleLine = true,modifier = Modifier.fillMaxWidth(),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                    val parsed = remember(invite) { CompanionInvite.parse(invite) }
                    if (parsed != null) Text(t("Host: ","Host: ") + parsed.address,color = Rek.Sub,fontSize = 12.sp)
                    else if (invite.isNotBlank()) Text(t("Convite inválido","Invalid invitation"),color = Rek.Amber,fontSize = 12.sp)
                    ActionButton(t("Solicitar conexão","Request connection"),Modifier.fillMaxWidth(),primary = true,
                        enabled = parsed != null) {
                        CompanionInvite.parse(invite)?.let { workspace.join(it,deviceName) }
                        invite = ""
                    }
                } else {
                    val state by client.state.collectAsState()
                    Text(when(state.phase) {
                        "approval" -> t("Aguardando aprovação do host…","Waiting for host approval…")
                        "connected" -> t("Conectado com TLS","Connected with TLS")
                        "denied" -> t("Convite expirado ou conexão recusada","Expired invitation or denied")
                        "disconnected" -> t("Conexão perdida","Connection lost")
                        "error" -> t("Não foi possível conectar com segurança","Secure connection failed")
                        else -> t("Conectando…","Connecting…")
                    },color = if (state.phase == "connected") Rek.Green else if (state.phase in listOf("error","denied","disconnected")) Rek.Amber else Rek.Sub,fontSize = 14.sp)
                    state.rttMs?.let { Text(t("Latência de controle: ","Control round trip: ") + it + " ms",
                        color = Rek.Accent,fontSize = 13.sp) }
                    if (state.phase == "connected") {
                        CompanionLayoutPanel(client,state,t)
                        SectionTitle(t("Câmera remota","Remote camera"))
                        val capturing = state.cameraStatus in listOf("opening","sending")
                        Text(when {
                            state.cameraStatus == "sending" -> t("ENVIANDO VÍDEO AO HOST","SENDING VIDEO TO HOST")
                            state.cameraStatus == "opening" -> t("Abrindo câmera…","Opening camera…")
                            state.cameraStatus == "error" -> t("Falha na câmera","Camera failed")
                            !state.cameraAllowed -> t("Aguardando autorização da câmera no host.","Waiting for host camera authorization.")
                            !cameraPermission -> t("Desconecte e autorize a câmera antes de parear.","Disconnect and grant camera permission before pairing.")
                            else -> t("Câmera desligada. Inicie somente quando desejar enviar vídeo.","Camera off. Start only when you want to send video.")
                        },color = if (capturing) Rek.Red else Rek.Sub,fontSize = 13.sp)
                        Segmented(listOf(true to t("Frontal","Front"),false to t("Traseira","Rear")),cameraFront,!capturing) {
                            cameraFront = it; cameraMirror = it
                        }
                        Toggle(t("Espelhar","Mirror"),null,cameraMirror,!capturing) { cameraMirror = it }
                        Toggle(t("Permitir transmissão pública","Allow public broadcast"),
                            t("Autoriza o host a incluir minha imagem na live e na gravação local. Desligado: apenas prévia.",
                                "Allow the host to include my video in the stream and local recording. Off: preview only."),
                            broadcastConsent,!capturing) { broadcastConsent = it }
                        ActionButton(if (capturing) t("Parar envio da câmera","Stop camera sharing") else t("Iniciar envio da câmera","Start camera sharing"),
                            Modifier.fillMaxWidth(),primary = !capturing,enabled = capturing || (state.cameraAllowed && cameraPermission)) {
                            if (capturing) client.stopCamera()
                            else client.startCamera(context,LiveCameraConfig(front = cameraFront,mirror = cameraMirror,
                                rotation = companionDisplayRotation(context)),broadcastConsent)
                        }
                        Text(t("Vídeo somente · até 640 × 480 e 10 FPS · sem microfone · a captura para ao sair do painel.",
                            "Video only · up to 640 × 480 at 10 FPS · no microphone · capture stops on leaving the panel."),
                            color = Rek.Sub,fontSize = 12.sp)
                    }
                    ActionButton(t("Desconectar","Disconnect"),Modifier.fillMaxWidth()) { workspace.close() }
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
private fun companionDisplayRotation(context: Context): Int =
    when (context.getSystemService(WindowManager::class.java).defaultDisplay.rotation) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

/** Decode only the selected peer's latest image, away from the UI thread.
 * Old frames expire, and nothing is written to the device's storage. */
@Composable
private fun CompanionCameraPreview(host: CompanionHost,id: String,name: String,t: (String,String) -> String) {
    val bitmap by produceState<Bitmap?>(null,host,id) {
        var last: CompanionCameraFrame? = null
        while (true) {
            val frame = host.frames.value[id]?.takeIf { SystemClock.elapsedRealtime()-it.receivedAt <= 1800L }
            if (frame !== last) {
                last = frame
                val decoded = if (frame == null) null else withContext(Dispatchers.Default) {
                    runCatching { frame.bitmap() }.getOrNull()
                }
                // Do not show a frame after the host revoked this source.
                value = if (frame != null && host.frames.value[id] != null) decoded else null
            }
            delay(100)
        }
    }
    SectionTitle(t("Prévia da câmera remota","Remote camera preview") + " · " + name)
    Box(Modifier.fillMaxWidth().height(210.dp).clip(RoundedCornerShape(14.dp)).background(Rek.Black)
        .border(1.dp,Rek.Line,RoundedCornerShape(14.dp)),contentAlignment = Alignment.Center) {
        val image = bitmap
        if (image != null) Image(image.asImageBitmap(),t("Câmera remota","Remote camera"),
            modifier = Modifier.fillMaxSize(),contentScale = ContentScale.Fit)
        else Text(t("Aguardando vídeo autorizado…","Waiting for authorized video…"),color = Rek.Sub,fontSize = 12.sp)
    }
    Text(t("Prévia local. Para transmitir, autorize no Companion e selecione a fonte no Live Studio.","Local preview. To broadcast, consent on the Companion and select the source in Live Studio."),
        color = Rek.Sub,fontSize = 12.sp)
}
