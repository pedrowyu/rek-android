package com.poise.android.rek

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

internal class RekUpdater(private val activity: RekActivity) {
    private val prefs = activity.getSharedPreferences("rek_updates", 0)
    var automatic by mutableStateOf(prefs.getBoolean("automatic", true)); private set
    var checking by mutableStateOf(false); private set
    var checked by mutableStateOf(false); private set
    var release by mutableStateOf<RekRelease?>(null); private set
    var error by mutableStateOf<String?>(null); private set
    var downloading by mutableStateOf(false); private set
    var progress by mutableFloatStateOf(0f); private set
    var file by mutableStateOf<File?>(null); private set
    var dialog by mutableStateOf(false); private set
    private var dismissedVersion: String? = null
    private var lastCheck: Long? = null
    private val pt get() = Locale.getDefault().language == "pt"
    private fun t(a: String, b: String) = if (pt) a else b
    val current: String get() = runCatching {
        activity.packageManager.getPackageInfo(activity.packageName, 0).versionName
    }.getOrNull() ?: "?"

    fun changeAutomatic(on: Boolean) {
        automatic = on
        prefs.edit().putBoolean("automatic", on).apply()
        if (on) { lastCheck = null; check(false) } else dialog = false
    }

    fun check(manual: Boolean) {
        if (checking || downloading || (!manual && !automatic)) return
        if (!manual && lastCheck?.let { SystemClock.elapsedRealtime() - it < 15 * 60_000 } == true) return
        if (MicService.state.value.active || MicService.state.value.finalizing || RekLiveService.state.value.busy) return
        checking = true
        error = null
        lastCheck = SystemClock.elapsedRealtime()
        activity.lifecycleScope.launch {
            try {
                val next = RekUpdateClient.latest(current)
                checked = true
                if (next?.version != release?.version) file = null
                release = next
                if (next != null && (manual || automatic && dismissedVersion != next.version)) dialog = true
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { checked = false; error = t("Não foi possível verificar. Tente novamente.", "Couldn't check for updates. Try again.") }
            finally { checking = false }
        }
    }

    fun show() { if (release != null) dialog = true }
    fun dismiss() { dismissedVersion = release?.version; dialog = false }

    fun openReleases() {
        runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RekUpdateClient.RELEASE_PAGE))) }
            .onFailure { error = t("Não foi possível abrir o navegador.", "Couldn't open the browser.") }
    }

    fun download() {
        val info = release ?: return
        if (downloading || MicService.state.value.active || MicService.state.value.finalizing || RekLiveService.state.value.busy) return
        downloading = true
        progress = 0f
        error = null
        file = null
        activity.lifecycleScope.launch {
            try {
                file = RekUpdateClient.download(activity, info) { p -> withContext(Dispatchers.Main) { progress = p } }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = t("Download ou validação falhou. O APK não será instalado.", "Download or verification failed. APK will not be installed.") }
            finally { downloading = false }
        }
    }

    fun install() {
        val apk = file ?: return
        val info = release ?: return
        if (MicService.state.value.active || MicService.state.value.finalizing || RekLiveService.state.value.busy) return
        activity.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { RekUpdateClient.verifyApk(activity, apk, info.version) }
                if (MicService.state.value.active || MicService.state.value.finalizing || RekLiveService.state.value.busy) return@launch
                if (!activity.packageManager.canRequestPackageInstalls()) {
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.packageName)))
                    error = t("Autorize o REK a instalar apps e volte para tocar em Instalar.", "Allow REK to install apps, then return and tap Install.")
                } else {
                    val uri = FileProvider.getUriForFile(activity, activity.packageName + ".files", apk)
                    activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    error = null
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = t("Não foi possível abrir o instalador.", "Couldn't open the installer.") }
        }
    }
}

@Composable
internal fun RekUpdatePanel(updater: RekUpdater, busy: Boolean, t: (String, String) -> String) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Rek.Card)
        .border(1.dp, Rek.Line, RoundedCornerShape(20.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle(t("Atualizações", "Updates"))
        Text("REK " + updater.current, color = Rek.Sub, fontSize = 13.sp)
        Toggle(t("Verificar ao abrir", "Check on launch"), t("Consulta apenas a release oficial no GitHub.", "Checks only the official GitHub release."), updater.automatic, !busy) { updater.changeAutomatic(it) }
        val status = when {
            updater.checking -> t("Verificando…", "Checking…")
            updater.release != null -> t("Nova versão: ", "New version: ") + updater.release!!.version
            updater.checked -> t("Você está na versão mais recente.", "You're up to date.")
            else -> t("Verifique se há novidades.", "Check for updates.")
        }
        Text(status, color = Rek.Text, fontSize = 13.sp)
        updater.error?.let { Text(it, color = Rek.Amber, fontSize = 12.sp) }
        ActionButton(if (updater.release != null) t("Ver atualização", "View update") else t("Verificar agora", "Check now"),
            Modifier.fillMaxWidth(), primary = updater.release != null, enabled = !busy && !updater.checking) {
            if (updater.release != null) updater.show() else updater.check(true)
        }
        if (updater.release != null) ActionButton(t("Verificar novamente", "Check again"), Modifier.fillMaxWidth(), enabled = !busy && !updater.checking && !updater.downloading) { updater.check(true) }
    }
}

@Composable
internal fun RekUpdateDialog(updater: RekUpdater, busy: Boolean, t: (String, String) -> String) {
    val release = updater.release ?: return
    if (!updater.dialog || busy) return
    AlertDialog(onDismissRequest = { if (!updater.downloading) updater.dismiss() },
        title = { Text(t("REK " + release.version + " disponível", "REK " + release.version + " available")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(t("Versão instalada: ", "Installed version: ") + updater.current, fontSize = 13.sp, color = Rek.Sub)
                Text(t("Novidades", "What's new"), color = Rek.Text)
                Box(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                    Text(release.notes.ifBlank { t("Veja a release oficial.", "See the official release.") }, fontSize = 13.sp)
                }
                if (updater.downloading) {
                    LinearProgressIndicator(progress = updater.progress, modifier = Modifier.fillMaxWidth())
                    Text(t("Baixando ", "Downloading ") + (updater.progress * 100).toInt() + "%")
                }
                updater.error?.let { Text(it, color = Rek.Amber, fontSize = 12.sp) }
                TextButton(onClick = { updater.openReleases() }) { Text(t("Abrir no GitHub", "Open on GitHub")) }
            }
        },
        confirmButton = {
            TextButton(enabled = !updater.downloading, onClick = {
                if (updater.file != null) updater.install() else updater.download()
            }) { Text(if (updater.file != null) t("Instalar", "Install") else t("Baixar APK", "Download APK")) }
        },
        dismissButton = { TextButton(enabled = !updater.downloading, onClick = { updater.dismiss() }) { Text(t("Mais tarde", "Later")) } })
}
