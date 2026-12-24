package com.poise.android.rek
import android.content.Intent
import android.content.ClipData
import androidx.core.content.FileProvider
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import java.io.File
import java.text.DateFormat
import java.util.Date

@Composable
internal fun LiveTracksStatusPanel(state: LiveStatus,t: (String,String) -> String) {
    if (state.tracksStatus == "recording") Text(t("Gravando faixas WAV separadas","Recording isolated WAV tracks"),color = Rek.Green,fontSize = 12.sp)
    if (state.tracksStatus == "error") Text(t("Faixas interrompidas: armazenamento ou escrita indisponível. A live não depende delas.",
        "Isolated tracks stopped: storage or write failure. The broadcast does not depend on them."),color = Rek.Amber,fontSize = 12.sp)
}
@Composable
internal fun LiveTracksExportPanel(state: LiveStatus,enabled: Boolean,t: (String,String) -> String) {
    val context = LocalContext.current
    val sessions = remember(state.phase,state.tracksStatus) {
        File(RecordingTracksStore.dir(context),"live_tracks").listFiles()?.filter {
            it.isDirectory && it.name.toLongOrNull() != null && File(it,"complete").isFile
        }?.sortedByDescending { it.name.toLong() }?.take(10).orEmpty()
    }
    var error by remember { mutableStateOf(false) }
    if (state.tracksStatus == "saved") Text(t("Faixas WAV salvas.","WAV tracks saved."),color = Rek.Green,fontSize = 12.sp)
    LiveTracksStatusPanel(state,t)
    if (sessions.isNotEmpty()) {
        SectionTitle(t("Exportar faixas locais","Export local tracks"))
        sessions.forEach { dir ->
            val date = DateFormat.getDateTimeInstance().format(Date(dir.name.toLong()))
            ActionButton(t("Compartilhar WAV · ","Share WAV · ")+date,Modifier.fillMaxWidth(),enabled = enabled) {
                try {
                    val files = dir.listFiles()?.filter { it.extension == "wav" && it.isFile }.orEmpty()
                    require(files.isNotEmpty())
                    val uris = ArrayList(files.map { FileProvider.getUriForFile(context,context.packageName+".files",it) })
                    val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                        type = "audio/wav"
                        putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        clipData = ClipData.newUri(context.contentResolver,"REK WAV",uris.first()).apply {
                            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                        }
                    }
                    context.startActivity(Intent.createChooser(intent,t("Exportar faixas","Export tracks")))
                    error = false
                } catch (_: Exception) { error = true }
            }
        }
    }
    if (error) Text(t("Não foi possível exportar as faixas.","Could not export tracks."),color = Rek.Amber,fontSize = 12.sp)
}
