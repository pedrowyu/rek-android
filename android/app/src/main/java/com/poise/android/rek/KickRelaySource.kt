package com.poise.android.rek
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

internal class KickRelayConfig private constructor(val url:URL,val token:String):LiveChatConfig {
    override fun source(publish:(CompanionChatSnapshot)->Unit)=KickRelaySource(this,publish)
    companion object {
        fun parse(url:String,token:String):KickRelayConfig?=runCatching {
            val u=URI(url.trim())
            require(u.scheme=="https"&&!u.host.isNullOrBlank()&&u.userInfo==null&&u.rawQuery==null&&u.rawFragment==null)
            require(u.path.endsWith("/messages"))
            require(token.matches(Regex("[A-Za-z0-9_-]{32,256}")))
            KickRelayConfig(u.toURL(),token)
        }.getOrNull()
    }
}
internal class KickRelaySource(private val config:KickRelayConfig,private val publish:(CompanionChatSnapshot)->Unit):LiveChatSource {
    private val closed=AtomicBoolean(false)
    @Volatile private var connection:HttpsURLConnection?=null
    private val worker=Thread({run()},"REK Kick relay")
    override fun start()=worker.start()
    private fun run(){
        while(!closed.get()){
            try{
                val conn=config.url.openConnection() as HttpsURLConnection
                connection=conn
                try{
                    conn.instanceFollowRedirects=false
                    conn.connectTimeout=8000;conn.readTimeout=8000
                    conn.setRequestProperty("Authorization","Bearer "+config.token)
                    conn.setRequestProperty("Accept","application/json")
                    require(conn.responseCode==200)
                    val bytes=conn.inputStream.use{input->
                        val out=java.io.ByteArrayOutputStream()
                        val buffer=ByteArray(4096)
                        while(true){val n=input.read(buffer);if(n<0)break;require(out.size()+n<=65536);out.write(buffer,0,n)}
                        out.toByteArray()
                    }
                    val a=JSONObject(String(bytes,Charsets.UTF_8)).getJSONArray("messages")
                    val messages=ArrayList<CompanionChatMessage>()
                    for(i in maxOf(0,a.length()-30) until a.length()){
                        val m=a.getJSONObject(i)
                        val id=m.optString("id").take(256)
                        val text=m.optString("text").take(500)
                        if(id.isNotBlank()&&text.isNotBlank()) messages.add(CompanionChatMessage(m.optString("author").take(80),text,id,"Kick"))
                    }
                    if(!closed.get())publish(CompanionChatSnapshot("active",messages))
                }finally{conn.disconnect();connection=null}
                Thread.sleep(2000)
            }catch(_:InterruptedException){return}
            catch(_:Exception){if(closed.get())return;publish(CompanionChatSnapshot("error"));try{Thread.sleep(5000)}catch(_:InterruptedException){return}}
        }
    }
    override fun close(){if(closed.compareAndSet(false,true)){connection?.disconnect();worker.interrupt()}}
}
