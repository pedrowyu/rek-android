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

@Composable
internal fun StudioAccountPanel(accounts:StudioAccounts,profile:LiveProfile,resolution:Int,enabled:Boolean,t:(String,String)->String,onTarget:(StudioAccountTarget)->Unit){
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val origin=StudioAccountApi.origin(context.getString(com.poise.android.R.string.rek_auth_base_url))
    val session=accounts.sessions[profile]
    var working by remember(profile){mutableStateOf(false)}
    var message by remember(profile){mutableStateOf("")}
    var title by remember(profile){mutableStateOf("")}
    var description by remember(profile){mutableStateOf("")}
    var privacy by remember(profile){mutableStateOf("unlisted")}
    var kids by remember(profile){mutableStateOf<String?>(null)}
    var prepared by remember(profile){mutableStateOf(false)}
    SectionTitle(t("Conta da plataforma","Platform account"))
    if(origin==null){
        Text(t("O login precisa do serviço oficial REK configurado nesta build. Por enquanto use RTMP manual.",
            "Sign-in requires the configured REK authorization service in this build. Use manual RTMP for now."),color=Rek.Amber,fontSize=12.sp)
        return
    }
    if(session==null){
        ActionButton(t("Conectar conta","Connect account"),Modifier.fillMaxWidth(),enabled=enabled&&!working){
            scope.launch{
                working=true;message=""
                try{
                    val s=withContext(Dispatchers.IO){StudioAccountApi.start(origin,profile)}
                    accounts.sessions[profile]=s
                    context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(s.browser)))
                }catch(e:CancellationException){throw e}
                catch(_:Exception){message=t("Não foi possível abrir a autorização.","Unable to open authorization.")}
                finally{working=false}
            }
        }
    }else if(!session.connected){
        Text(t("Autorize no navegador e volte ao REK.","Authorize in the browser and return to REK."),color=Rek.Sub,fontSize=12.sp)
        ActionButton(t("Reabrir autorização","Open authorization again"),Modifier.fillMaxWidth(),enabled=enabled&&!working){
            runCatching{context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(session.browser)))}
        }
        LaunchedEffect(session.token){
            try{
                while(true){
                    delay(2500)
                    val ready=withContext(Dispatchers.IO){StudioAccountApi.poll(session)}
                    if(ready!=null){accounts.sessions[profile]=ready;break}
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){
                accounts.sessions.remove(profile)
                message=t("Autorização expirada, recusada ou indisponível.","Authorization expired, denied or unavailable.")
            }
        }
    }else{
        Text(t("Conectado: ","Connected: ")+session.name,color=Rek.Green,fontSize=13.sp)
        if(profile==LiveProfile.TIKTOK){
            Text(t("Login de perfil. Acesso TikTok LIVE de terceiros ainda depende de aprovação específica; use a chave fornecida à sua conta.",
                "Profile sign-in only. Third-party TikTok LIVE access requires specific approval; use your authorized stream key."),color=Rek.Amber,fontSize=12.sp)
        }else{
            OutlinedTextField(title,{title=it.take(100)},label={Text(t("Título da live","Live title"))},enabled=enabled&&!working,singleLine=true,modifier=Modifier.fillMaxWidth())
            if(profile==LiveProfile.YOUTUBE){
                OutlinedTextField(description,{description=it.take(1000)},label={Text(t("Descrição","Description"))},enabled=enabled&&!working,modifier=Modifier.fillMaxWidth())
                SelectBox(listOf("unlisted" to t("Não listado","Unlisted"),"private" to t("Privado","Private"),"public" to t("Público","Public")),privacy,enabled&&!working){privacy=it;prepared=false}
                SelectBox(listOf("unset" to t("Selecione o público infantil","Select child audience setting"),"no" to t("Não é para crianças","Not made for kids"),"yes" to t("É para crianças","Made for kids")),kids?:"unset",enabled&&!working){kids=it.takeUnless{v->v=="unset"}}
            }
            if(prepared)Text(t("Destino preparado. Confirme a captura na página inicial da live.","Destination prepared. Confirm capture on the live overview."),color=Rek.Green,fontSize=12.sp)
            ActionButton(t("Preparar transmissão","Prepare broadcast"),Modifier.fillMaxWidth(),enabled=enabled&&!working&&title.isNotBlank()&&(profile!=LiveProfile.YOUTUBE||kids!=null)){
                scope.launch{
                    working=true;message="";prepared=false
                    try{
                        val target=withContext(Dispatchers.IO){StudioAccountApi.prepare(session,title,description,privacy,kids=="yes",resolution)}
                        onTarget(target);prepared=true
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){message=t("A plataforma não autorizou o destino. Verifique as permissões de LIVE.","Platform did not authorize the destination. Check LIVE permissions.")}
                    finally{working=false}
                }
            }
        }
    }
    if(session!=null)ActionButton(t("Desconectar / cancelar","Disconnect / cancel"),Modifier.fillMaxWidth(),enabled=enabled&&!working){
        accounts.sessions.remove(profile);prepared=false
        onTarget(StudioAccountTarget("",""))
        scope.launch{withContext(Dispatchers.IO){runCatching{StudioAccountApi.disconnect(session)}}}
    }
    if(message.isNotEmpty())Text(message,color=Rek.Amber,fontSize=12.sp)
}
