package com.poise.android.rek

import android.media.MediaPlayer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Beta 21 UI: optional MossFormer2 model download (Settings › Microphone & AI) and the
 * "Limpar ruído (IA)" flow from the gallery player — 15 s A/B preview first, then a background
 * job that saves a cleaned copy. The original recording is never touched.
 */


/** Localized cleanup/preview/download error text; unknown details stay visible for diagnosis. */
fun mossErrorText(code: String, pt: Boolean): String {
    fun t(a: String, b: String) = if (pt) a else b
    return when {
        code == MossCleanService.ERR_CANCELLED -> t("Limpeza cancelada.", "Cleanup cancelled.")
        code == MossCleanService.ERR_VOICE_TRACK_NOT_FOUND -> t(
            "a trilha de voz separada desta gravação não foi encontrada no app, " +
                "então não dá para limpar só o microfone sem afetar o resto.",
            "this recording's separate voice track was not found in the app, " +
                "so the microphone cannot be cleaned alone.")
        code == MossCleanService.ERR_MODEL_NOT_DOWNLOADED -> t(
            "o modelo MossFormer2 ainda não foi baixado (Ajustes › Microfone e IA).",
            "the MossFormer2 model has not been downloaded yet (Settings › Microphone & AI).")
        code == MossCleanService.ERR_NO_SOURCE_VIDEO -> t(
            "o vídeo original não foi encontrado.", "the original video was not found.")
        code == MossCleanService.ERR_EMPTY_VOICE_TRACK -> t(
            "a trilha de voz desta gravação está vazia.", "this recording's voice track is empty.")
        code.startsWith("HTTP ") -> t(
            "o servidor respondeu $code ao baixar o modelo.", "the server answered $code while downloading the model.")
        code == "sha256 mismatch" || code.startsWith("size ") -> t(
            "o modelo baixado veio incompleto ou corrompido; tente baixar de novo no Wi-Fi.",
            "the downloaded model was incomplete or corrupted; try downloading again on Wi-Fi.")
        else -> code
    }
}

/** "~45 s" / "~3 min 20 s" for cleanup estimates; always marked approximate. */
fun mossEtaText(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    return when {
        s < 60 -> "~$s s"
        s % 60 == 0L -> "~${s / 60} min"
        else -> "~${s / 60} min ${s % 60} s"
    }
}

@Composable
fun MossModelSection(pt: Boolean) {
    val context = LocalContext.current
    fun t(a: String, b: String) = if (pt) a else b
    var installed by remember { mutableStateOf(MossFormerModel.isInstalled(context)) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val cancel = remember { AtomicBoolean(false) }

    SectionTitle(t("Limpeza pós-gravação", "Post-recording cleanup"))
    Text(t("MossFormer2 · opcional · 94 MB · no aparelho.", "MossFormer2 · optional · 94 MB · on device."),
        color = Rek.Sub, fontSize = 12.sp)
    when {
        downloading -> {
            val p = progress
            if (p == null || p < 0f) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(color = Rek.Cyan)
                    Text(t("Verificando o modelo…", "Verifying the model…"), color = Rek.Text, fontSize = 14.sp)
                }
            } else {
                LinearProgressIndicator(progress = p, color = Rek.Cyan, modifier = Modifier.fillMaxWidth())
                Text(t("Baixando modelo… ${(p * 100).toInt()}%", "Downloading model… ${(p * 100).toInt()}%"),
                    color = Rek.Sub, fontSize = 13.sp)
            }
            ActionButton(t("Cancelar download", "Cancel download"), Modifier.fillMaxWidth()) { cancel.set(true) }
        }
        installed -> {
            Badge(t("Modelo instalado ✓", "Model installed ✓"), Rek.Green)
            ActionButton(t("Apagar modelo (94 MB)", "Delete model (94 MB)"), Modifier.fillMaxWidth()) {
                MossFormerModel.delete(context)
                installed = false
            }
        }
        else -> ActionButton(t("Baixar modelo MossFormer2 (94 MB)", "Download MossFormer2 model (94 MB)"),
            Modifier.fillMaxWidth(), primary = true) {
            downloading = true; error = null; cancel.set(false); progress = 0f
            thread(name = "REK model download") {
                val result = runCatching {
                    MossFormerModel.download(context, cancel) { f -> progress = f }
                }
                downloading = false
                installed = MossFormerModel.isInstalled(context)
                if (result.isFailure && !cancel.get()) {
                    error = result.exceptionOrNull()?.message ?: "?"
                }
            }
        }
    }
    error?.let {
        Text(t("Falha no download: ", "Download failed: ") + mossErrorText(it, pt), color = Rek.Red, fontSize = 13.sp)
    }
    Text(
        t("Créditos: MossFormer2_SE_48K, Alibaba SLAB / ClearerVoice-Studio (Apache-2.0), " +
            "exportação ONNX INT8 verificada por SHA-256. DeepFilterNet3 e GTCRN: Poise (MIT).",
            "Credits: MossFormer2_SE_48K, Alibaba SLAB / ClearerVoice-Studio (Apache-2.0), " +
            "INT8 ONNX export verified by SHA-256. DeepFilterNet3 and GTCRN: Poise (MIT)."),
        color = Rek.Sub, fontSize = 12.sp
    )
}

@Composable
fun MossCleanDialog(video: RekVideo, pt: Boolean, onClose: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    fun t(a: String, b: String) = if (pt) a else b
    var tracks by remember { mutableStateOf<RecordingTracks?>(null) }
    var tracksLoaded by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<MossPreview.Result?>(null) }
    var previewing by remember { mutableStateOf(false) }
    var previewError by remember { mutableStateOf<String?>(null) }
    var estimateSeconds by remember { mutableStateOf<Long?>(null) }
    var estimateWindows by remember { mutableStateOf(0) }
    var playing by remember { mutableStateOf<String?>(null) }
    val player = remember { MediaPlayer() }
    val job by MossCleanService.state.collectAsState()
    val modelInstalled = remember { MossFormerModel.isInstalled(context) }

    LaunchedEffect(video.uri) {
        tracks = withContext(Dispatchers.IO) { RecordingTracksStore.find(context, video) }
        tracksLoaded = true
    }
    // Pre-start estimate: sample windows of the voice track (pauses and noise-only
    // stretches are skipped by the cleanup, so they do not count) and price the rest
    // at this phone's measured rate. Sampled on the raw voice, before bleed cancel,
    // so it is approximate by design.
    LaunchedEffect(tracks?.id) {
        val tr = tracks ?: return@LaunchedEffect
        val plan = withContext(Dispatchers.IO) {
            runCatching { MossFormerCleaner.scanPlan(tr.rawVoice, sampleLimit = 90) }.getOrNull()
        } ?: return@LaunchedEffect
        estimateWindows = plan.modelWindows
        estimateSeconds = plan.estimateMs(MossCleanService.msPerWindow(context)) / 1000
    }
    DisposableEffect(Unit) { onDispose { runCatching { player.release() } } }

    fun play(file: File, label: String) {
        runCatching {
            player.reset()
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener { playing = null }
            player.prepare()
            player.start()
            playing = label
        }
    }

    AlertDialog(
        onDismissRequest = { if (!job.running) onClose() },
        containerColor = Rek.Card, titleContentColor = Rek.Text, textContentColor = Rek.Text,
        title = {
            Text(t("Limpar ruído (IA)", "Clean noise (AI)"),
                fontFamily = Rek.Display, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    t("O MossFormer2 limpa só a trilha do seu microfone. Jogo, voice chat e amigos " +
                        "ficam intocados, e o resultado é uma cópia nova na galeria — o original fica como está.",
                        "MossFormer2 cleans only your microphone track. Game, voice chat and friends " +
                        "stay untouched, and the result is a new gallery copy — the original stays as is."),
                    color = Rek.Sub, fontSize = 13.sp
                )
                when {
                    !tracksLoaded -> CircularProgressIndicator(color = Rek.Cyan)
                    tracks == null -> Text(
                        t("Esta gravação não tem a trilha de voz separada no app (arquivos apagados ou " +
                            "gravação de outro aparelho), então não dá para limpar só o microfone sem afetar o resto.",
                            "This recording has no separate voice track in the app (files deleted or " +
                            "recorded on another phone), so the microphone cannot be cleaned alone."),
                        color = Rek.Amber, fontSize = 13.sp
                    )
                    !modelInstalled -> Text(
                        t("Baixe o modelo MossFormer2 (94 MB) em Ajustes › Microfone e IA primeiro.",
                            "Download the MossFormer2 model (94 MB) in Settings › Microphone & AI first."),
                        color = Rek.Amber, fontSize = 13.sp
                    )
                    job.running && job.recordingId == tracks!!.id -> {
                        val p = job.progress
                        if (p != null) LinearProgressIndicator(progress = p, color = Rek.Cyan,
                            modifier = Modifier.fillMaxWidth())
                        Text(
                            when (job.phase) {
                                "clean" -> t("Limpando sua voz… ${((p ?: 0f) * 100).toInt()}%",
                                    "Cleaning your voice… ${((p ?: 0f) * 100).toInt()}%")
                                "remix" -> t("Remixando com o áudio interno…", "Remixing with internal audio…")
                                "save" -> t("Salvando cópia na galeria…", "Saving copy to gallery…")
                                else -> t("Preparando…", "Preparing…")
                            },
                            color = Rek.Text, fontSize = 14.sp
                        )
                        val etaLeft = job.etaSeconds
                        if (job.phase == "clean" && etaLeft != null) {
                            Text(
                                t("Restam ${mossEtaText(etaLeft)} de limpeza" +
                                    if (job.cleanWindowsTotal > 0)
                                        " (${job.cleanWindowsDone}/${job.cleanWindowsTotal} trechos com voz)" else "",
                                    "${mossEtaText(etaLeft)} of cleaning left" +
                                    if (job.cleanWindowsTotal > 0)
                                        " (${job.cleanWindowsDone}/${job.cleanWindowsTotal} voice stretches)" else ""),
                                color = Rek.Sub, fontSize = 12.sp
                            )
                        }
                        Text(t("Pode sair do app; o original já está salvo na galeria.",
                            "You can leave the app; the original is already saved in the gallery."),
                            color = Rek.Sub, fontSize = 12.sp)
                    }
                    job.doneGalleryUri != null && job.recordingId == tracks!!.id -> {
                        Badge(t("Cópia limpa salva na galeria ✓", "Cleaned copy saved to gallery ✓"), Rek.Green)
                        job.detail?.let { Text(it, color = Rek.Sub, fontSize = 12.sp) }
                    }
                    else -> {
                        if (!tracks!!.exact) Text(
                            t("Gravação antiga: trilhas encontradas pelo nome, volumes padrão na remixagem.",
                                "Older recording: tracks found by name, default volumes in the remix."),
                            color = Rek.Sub, fontSize = 12.sp
                        )
                        job.error?.takeIf { job.recordingId == tracks!!.id }?.let {
                            Text(
                                if (it == MossCleanService.ERR_CANCELLED) mossErrorText(it, pt)
                                else t("Falha na limpeza: ", "Cleanup failed: ") + mossErrorText(it, pt),
                                color = Rek.Red, fontSize = 13.sp
                            )
                        }
                        previewError?.let {
                            Text(t("Falha na prévia: ", "Preview failed: ") + mossErrorText(it, pt), color = Rek.Red, fontSize = 13.sp)
                        }
                        estimateSeconds?.let { eta ->
                            Text(
                                t("Limpar a gravação inteira leva ${mossEtaText(eta)} " +
                                    "(estimativa pelos $estimateWindows trechos com voz; pausas são puladas).",
                                    "Cleaning the whole recording takes ${mossEtaText(eta)} " +
                                    "(estimated from $estimateWindows voice stretches; pauses are skipped)."),
                                color = Rek.Sub, fontSize = 12.sp
                            )
                        }
                        val pv = preview
                        if (pv == null) {
                            ActionButton(
                                if (previewing) t("Gerando prévia de 15 s…", "Rendering 15 s preview…")
                                else t("Ouvir prévia de 15 s (antes/depois)", "Hear 15 s preview (before/after)"),
                                Modifier.fillMaxWidth(), enabled = !previewing
                            ) {
                                previewing = true; previewError = null
                                thread(name = "REK moss preview") {
                                    val result = runCatching {
                                        MossPreview.render(context, tracks!!, AtomicBoolean(false))
                                    }
                                    previewing = false
                                    preview = result.getOrNull()
                                    if (result.isFailure) {
                                        previewError = result.exceptionOrNull()?.message ?: "?"
                                    }
                                }
                            }
                        } else {
                            Text(t("Prévia a partir de ${clock(pv.startSeconds)} da gravação:",
                                "Preview from ${clock(pv.startSeconds)} into the recording:"),
                                color = Rek.Sub, fontSize = 13.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                ActionButton(
                                    if (playing == "original") t("▶ Original…", "▶ Original…") else t("Ouvir original", "Hear original"),
                                    Modifier.weight(1f)
                                ) { play(pv.original, "original") }
                                ActionButton(
                                    if (playing == "cleaned") t("▶ Limpo…", "▶ Cleaned…") else t("Ouvir limpo", "Hear cleaned"),
                                    Modifier.weight(1f), primary = true
                                ) { play(pv.cleaned, "cleaned") }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val tr = tracks
            when {
                job.running && job.recordingId == tr?.id ->
                    TextButton(onClick = { MossCleanService.cancel() }) {
                        Text(t("Cancelar limpeza", "Cancel cleanup"), color = Rek.Red)
                    }
                job.doneGalleryUri != null && job.recordingId == tr?.id ->
                    TextButton(onClick = { MossCleanService.clearResult(); onDone() }) {
                        Text(t("Ver na galeria", "See in gallery"), color = Rek.Cyan)
                    }
                tr != null && modelInstalled ->
                    TextButton(onClick = {
                        runCatching { player.stop() }
                        MossCleanService.start(context, video, tr)
                    }) {
                        Text(t("Limpar gravação inteira", "Clean whole recording"), color = Rek.Cyan)
                    }
            }
        },
        dismissButton = {
            TextButton(onClick = onClose, enabled = !job.running) {
                Text(t("Fechar", "Close"), color = Rek.Sub)
            }
        }
    )
}
