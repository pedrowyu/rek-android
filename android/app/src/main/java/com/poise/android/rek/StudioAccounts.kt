package com.poise.android.rek

import android.os.SystemClock
import androidx.compose.runtime.mutableStateMapOf
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

/** Access tokens from the provider never enter Android. The broker session is
 * an opaque, short-lived bearer held only in the process. No automatic publication. */
internal class StudioAccountSession(val origin:String,val provider:String,val token:String,val browser:String,
    val expiresAt:Long,val name:String="",val connected:Boolean=false) {
    fun ready(name:String)=StudioAccountSession(origin,provider,token,browser,expiresAt,name,true)
}
internal class StudioAccountTarget(val endpoint:String,val key:String)
internal class StudioAccounts {
    companion object { val PROFILES=setOf(LiveProfile.YOUTUBE,LiveProfile.TWITCH,LiveProfile.KICK,LiveProfile.TIKTOK) }
    val sessions=mutableStateMapOf<LiveProfile,StudioAccountSession>()
}

internal object StudioAccountApi {
    fun origin(value:String):String?=runCatching {
        val u=URI(value.trim())
        require(u.scheme=="https"&&!u.host.isNullOrBlank()&&u.userInfo==null&&u.rawPath.orEmpty().isEmpty()&&u.rawQuery==null&&u.rawFragment==null)
        require(u.port in -1..65535&&u.port!=0)
        u.toASCIIString()
    }.getOrNull()
    fun provider(profile:LiveProfile)=profile.name.lowercase(java.util.Locale.ROOT)
    private fun request(base:String,path:String,method:String,token:String?=null,body:JSONObject?=null):JSONObject {
        val conn=URI(checkNotNull(origin(base))+path).toURL().openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects=false
            conn.connectTimeout=12000;conn.readTimeout=20000
            conn.requestMethod=method
            conn.setRequestProperty("Accept","application/json")
            token?.let { conn.setRequestProperty("Authorization","Bearer "+it) }
            if(body!=null){
                conn.doOutput=true
                conn.setRequestProperty("Content-Type","application/json")
                conn.outputStream.use{it.write(body.toString().toByteArray(Charsets.UTF_8))}
            }
            check(conn.responseCode in 200..299){"Account service unavailable"}
            val bytes=conn.inputStream.use{ input ->
                val output=java.io.ByteArrayOutputStream();val buffer=ByteArray(4096)
                while(true){val n=input.read(buffer);if(n<0)break;require(output.size()+n<=65536);output.write(buffer,0,n)}
                output.toByteArray()
            }
            return JSONObject(String(bytes,Charsets.UTF_8))
        }finally{conn.disconnect()}
    }
    fun start(base:String,profile:LiveProfile):StudioAccountSession {
        require(profile in StudioAccounts.PROFILES)
        val p=provider(profile)
        val response=request(base,"/v1/connect/"+p,"POST",body=JSONObject())
        val token=response.getString("session")
        require(token.matches(Regex("[A-Za-z0-9_-]{43}")))
        val browser=response.getString("browser")
        val u=URI(browser)
        require(u.scheme=="https"&&u.rawAuthority==URI(base).rawAuthority&&u.rawPath.startsWith("/authorize/")&&u.userInfo==null&&u.rawQuery==null&&u.rawFragment==null)
        val ttl=response.optInt("expiresIn",600).coerceIn(1,600)
        return StudioAccountSession(base,p,token,browser,SystemClock.elapsedRealtime()+ttl*1000L)
    }
    fun poll(s:StudioAccountSession):StudioAccountSession? {
        check(SystemClock.elapsedRealtime()<s.expiresAt)
        val json=request(s.origin,"/v1/session","GET",s.token)
        return when(json.getString("status")){
            "pending"->null
            "connected"->s.ready(json.optString("account").take(80))
            else->error("Authorization unsuccessful")
        }
    }
    fun prepare(s:StudioAccountSession,title:String,description:String,privacy:String,madeForKids:Boolean,resolution:Int):StudioAccountTarget {
        require(s.connected&&s.provider!="tiktok")
        val json=request(s.origin,"/v1/prepare","POST",s.token,JSONObject().put("title",title.take(100))
            .put("description",description.take(1000)).put("privacy",privacy).put("madeForKids",madeForKids).put("resolution",resolution))
        val endpoint=json.getString("endpoint");val key=json.getString("key")
        require(LiveDestination.parse(endpoint,key)?.secure==true){"Unsupported ingest"}
        return StudioAccountTarget(endpoint,key)
    }
    fun disconnect(s:StudioAccountSession){request(s.origin,"/v1/session","DELETE",s.token)}
}
