package com.poise.android.rek

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*

private fun accountError(e: Exception, t: (String, String) -> String): String {
    val code = (e as? StudioAccountException)?.code ?: "network"
    return when (code) {
        "reauth_required", "session_expired" -> t(
            "A autorização expirou ou foi revogada. Conecte a conta novamente.",
            "Authorization expired or was revoked. Connect the account again.")
        "scope_missing" -> t(
            "Faltou permissão na autorização. Desconecte, conecte de novo e aceite todas as permissões pedidas.",
            "A permission was missing. Disconnect, reconnect and accept every requested permission.")
        "live_not_enabled" -> t(
            "Este canal ainda não está liberado para lives na plataforma.",
            "This channel is not enabled for live streaming on the platform yet.")
        "no_channel" -> t(
            "Nenhum canal encontrado nesta conta. Entre com a conta dona do canal.",
            "No channel found on this account. Sign in with the channel owner account.")
        "quota_exceeded" -> t(
            "Limite diário da API da plataforma atingido. Tente amanhã ou use RTMP manual.",
            "Platform API daily quota reached. Try tomorrow or use manual RTMP.")
        "rate_limited" -> t(
            "Muitas tentativas. Aguarde um pouco e tente de novo.",
            "Too many attempts. Wait a bit and try again.")
        "category_not_found" -> t(
            "Categoria não encontrada com esse nome exato. Confira a escrita na plataforma ou deixe em branco.",
            "Category not found with that exact name. Check the spelling on the platform or leave it blank.")
        "provider_not_configured" -> t(
            "Este provedor ainda não foi configurado no serviço REK. Use RTMP manual.",
            "This provider is not configured on the REK service yet. Use manual RTMP.")
        "unsupported_ingest" -> t(
            "A plataforma devolveu um destino RTMPS não suportado. Use a URL/chave do painel da conta.",
            "The platform returned an unsupported RTMPS destination. Use the URL/key from your account dashboard.")
        "invalid_request" -> t(
            "Confira título, descrição, privacidade e público infantil.",
            "Check title, description, privacy and child audience setting.")
        "network" -> t(
            "Sem conexão com o serviço de contas. Confira a internet e tente de novo.",
            "No connection to the account service. Check your internet and try again.")
        else -> t(
            "A plataforma não autorizou agora. Tente de novo ou use RTMP manual.",
            "The platform did not authorize this now. Try again or use manual RTMP.")
    }
}

@Composable
internal fun StudioAccountPanel(
    accounts: StudioAccounts, profile: LiveProfile, resolution: Int, enabled: Boolean,
    t: (String, String) -> String, onTarget: (StudioAccountTarget) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val origin = StudioAccountApi.origin(context.getString(com.poise.android.R.string.rek_auth_base_url))
    val session = accounts.sessions[profile]
    var working by remember(profile) { mutableStateOf(false) }
    var message by remember(profile) { mutableStateOf("") }
    var title by remember(profile) { mutableStateOf("") }
    var description by remember(profile) { mutableStateOf("") }
    var category by remember(profile) { mutableStateOf("") }
    var privacy by remember(profile) { mutableStateOf("unlisted") }
    var kids by remember(profile) { mutableStateOf<String?>(null) }
    var prepared by remember(profile) { mutableStateOf(false) }
    val titleMax = if (profile == LiveProfile.TWITCH) 140 else 100

    fun invalidate() {
        // Editing the setup after preparing must not leave a stale destination.
        if (prepared) onTarget(StudioAccountTarget("", ""))
        prepared = false
    }
    fun forget(s: StudioAccountSession?) {
        accounts.sessions.remove(profile)
        StudioAccountStore.clear(context, profile)
        invalidate()
    }

    SectionTitle(t("Conta da plataforma", "Platform account"))
    if (origin == null) {
        Text(t("O login precisa do serviço oficial REK configurado nesta build. Por enquanto use RTMP manual.",
            "Sign-in requires the configured REK authorization service in this build. Use manual RTMP for now."),
            color = Rek.Amber, fontSize = 12.sp)
        return
    }

    // Restore a persisted session (pending or connected) and renew it with
    // the broker, which refreshes the provider token server-side.
    LaunchedEffect(profile, origin) {
        if (accounts.sessions[profile] == null) {
            val stored = withContext(Dispatchers.IO) { StudioAccountStore.load(context, profile, origin) }
            if (stored != null) {
                accounts.sessions[profile] = stored
                if (stored.connected) {
                    try {
                        val renewed = withContext(Dispatchers.IO) { StudioAccountApi.status(stored) }
                        if (renewed != null) {
                            accounts.sessions[profile] = renewed
                            withContext(Dispatchers.IO) { StudioAccountStore.save(context, profile, renewed) }
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        if ((e as? StudioAccountException)?.terminal == true) {
                            forget(stored)
                            message = accountError(e, t)
                        } else {
                            message = accountError(e, t)
                        }
                    }
                }
            }
        }
    }

    if (session == null) {
        Text(t("Conecte uma vez: a sessão fica salva neste aparelho e renova sozinha. Desconectar revoga o acesso na plataforma.",
            "Connect once: the session stays on this device and renews itself. Disconnecting revokes platform access."),
            color = Rek.Sub, fontSize = 12.sp)
        ActionButton(t("Conectar conta", "Connect account"), Modifier.fillMaxWidth(), enabled = enabled && !working) {
            scope.launch {
                working = true; message = ""
                var started: StudioAccountSession? = null
                try {
                    val s = withContext(Dispatchers.IO) { StudioAccountApi.start(origin, profile) }
                    started = s
                    accounts.sessions[profile] = s
                    withContext(Dispatchers.IO) { StudioAccountStore.save(context, profile, s) }
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(s.browser)))
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    started?.let { s ->
                        forget(s)
                        scope.launch { withContext(Dispatchers.IO) { runCatching { StudioAccountApi.disconnect(s) } } }
                    }
                    message = accountError(e, t)
                } finally { working = false }
            }
        }
    } else if (!session.connected) {
        Text(t("Autorize no navegador e volte ao REK.", "Authorize in the browser and return to REK."),
            color = Rek.Sub, fontSize = 12.sp)
        ActionButton(t("Reabrir autorização", "Open authorization again"), Modifier.fillMaxWidth(),
            enabled = enabled && !working) {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(session.browser))) }
                .onFailure { message = accountError(it as? Exception ?: Exception(), t) }
        }
        LaunchedEffect(session.token) {
            try {
                while (System.currentTimeMillis() < session.expiresAt) {
                    delay(3000)
                    val ready = try {
                        withContext(Dispatchers.IO) { StudioAccountApi.status(session) }
                    } catch (e: StudioAccountException) {
                        if (e.transient) continue else throw e
                    }
                    if (ready != null) {
                        accounts.sessions[profile] = ready
                        withContext(Dispatchers.IO) { StudioAccountStore.save(context, profile, ready) }
                        break
                    }
                }
                if (accounts.sessions[profile]?.connected != true &&
                    System.currentTimeMillis() >= session.expiresAt) {
                    forget(session)
                    message = t("Autorização expirada. Conecte novamente.",
                        "Authorization expired. Connect again.")
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                forget(session)
                message = accountError(e, t)
            }
        }
    } else {
        Text(t("Conectado: ", "Connected: ") + session.name, color = Rek.Green, fontSize = 13.sp)
        OutlinedTextField(title, { title = it.take(titleMax); invalidate() },
            label = { Text(t("Título da live", "Live title") + " (" + title.length + "/" + titleMax + ")") },
            enabled = enabled && !working, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (profile == LiveProfile.YOUTUBE) {
            OutlinedTextField(description, { description = it.take(5000); invalidate() },
                label = { Text(t("Descrição", "Description") + " (" + description.length + "/5000)") },
                enabled = enabled && !working, modifier = Modifier.fillMaxWidth())
            SelectBox(listOf(
                "unlisted" to t("Não listado", "Unlisted"),
                "private" to t("Privado", "Private"),
                "public" to t("Público", "Public"),
            ), privacy, enabled && !working) { privacy = it; invalidate() }
            SelectBox(listOf(
                "unset" to t("Selecione o público infantil", "Select child audience setting"),
                "no" to t("Não é para crianças", "Not made for kids"),
                "yes" to t("É para crianças", "Made for kids"),
            ), kids ?: "unset", enabled && !working) {
                kids = it.takeUnless { v -> v == "unset" }; invalidate()
            }
            Text(t("Preparar cria o evento no YouTube com essa privacidade. Se cancelar a captura, apague o evento no YouTube Studio.",
                "Preparing creates the YouTube event with this privacy. If you cancel capture, delete the event in YouTube Studio."),
                color = Rek.Sub, fontSize = 12.sp)
        } else {
            OutlinedTextField(category, { category = it.take(100); invalidate() },
                label = { Text(t("Categoria (nome exato, opcional)", "Category (exact name, optional)")) },
                enabled = enabled && !working, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text(t("Em branco mantém a categoria atual do canal. A chave de transmissão é buscada na sua conta ao preparar e nunca fica salva no aparelho.",
                "Blank keeps the channel's current category. The stream key is fetched from your account when preparing and is never saved on the device."),
                color = Rek.Sub, fontSize = 12.sp)
        }
        if (prepared) Text(t("Destino preparado. Confirme a captura na página inicial da live.",
            "Destination prepared. Confirm capture on the live overview."),
            color = Rek.Green, fontSize = 12.sp)
        ActionButton(t("Preparar transmissão", "Prepare broadcast"), Modifier.fillMaxWidth(),
            enabled = enabled && !working && title.isNotBlank() &&
                (profile != LiveProfile.YOUTUBE || kids != null)) {
            scope.launch {
                working = true; message = ""; invalidate()
                try {
                    val target = withContext(Dispatchers.IO) {
                        StudioAccountApi.prepare(session, title, description, privacy,
                            kids == "yes", resolution, category)
                    }
                    onTarget(target); prepared = true
                    if (target.category != null) {
                        message = t("Categoria aplicada: ", "Category applied: ") + target.category
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if ((e as? StudioAccountException)?.terminal == true) forget(session)
                    message = accountError(e, t)
                } finally { working = false }
            }
        }
    }

    if (session != null) {
        ActionButton(t("Desconectar e revogar acesso", "Disconnect and revoke access"),
            Modifier.fillMaxWidth(), enabled = enabled && !working) {
            val current = session
            forget(current)
            onTarget(StudioAccountTarget("", ""))
            scope.launch {
                val revoked = withContext(Dispatchers.IO) {
                    runCatching { StudioAccountApi.disconnect(current) }.getOrDefault(false)
                }
                message = if (revoked) {
                    t("Desconectado e acesso revogado na plataforma.",
                        "Disconnected and platform access revoked.")
                } else {
                    t("Sessão apagada neste aparelho, mas a plataforma não confirmou a revogação. Revogue o REK nas configurações de aplicativos conectados da plataforma.",
                        "Session deleted on this device, but the platform did not confirm revocation. Revoke REK in the platform's connected-apps settings.")
                }
            }
        }
    }
    if (message.isNotEmpty()) Text(message, color = Rek.Amber, fontSize = 12.sp)
}
