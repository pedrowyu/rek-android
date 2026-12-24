package com.poise.android.rek

import androidx.compose.runtime.mutableStateOf

/** Provider-qualified history. Deleted messages are removed without resetting
 * the order of messages still present in a provider's latest snapshot. */
internal class StudioChatMux(private val providers:Set<String>) {
    private val statuses=providers.associateWith{"waiting"}.toMutableMap()
    private val messages=linkedMapOf<Pair<String,String>,CompanionChatMessage>()
    @Synchronized fun update(platform:String,snapshot:CompanionChatSnapshot):CompanionChatSnapshot {
        require(platform in providers)
        statuses[platform]=snapshot.status
        val entries=if(snapshot.status=="active") snapshot.messages.takeLast(30).mapIndexed { i,m ->
            (platform to m.id.ifBlank { i.toString()+":"+m.author+":"+m.text }) to m.copy(platform=platform)
        } else emptyList()
        val keys=entries.map { it.first }.toSet()
        messages.keys.removeAll { it.first==platform && it !in keys }
        for((key,value) in entries) messages[key]=value
        val status=when {
            statuses.values.any{it=="active"} -> "active"
            statuses.values.any{it=="waiting"} -> "waiting"
            statuses.values.any{it=="error"} -> "error"
            statuses.values.any{it=="quota"} -> "quota"
            else -> "ended"
        }
        return CompanionChatSnapshot(status,messages.values.toList().takeLast(30))
    }
}
internal class StudioMultiChatConfig(private val configs:Map<String,LiveChatConfig>):LiveChatConfig {
    override fun source(publish:(CompanionChatSnapshot)->Unit):LiveChatSource=object:LiveChatSource {
        private val mux=StudioChatMux(configs.keys)
        private val lock=Any()
        private var closed=false
        private val sources=mutableListOf<LiveChatSource>()
        override fun start() {
            synchronized(lock) {
                if(closed || sources.isNotEmpty()) return
                for((platform,config) in configs) {
                    try {
                        val child=config.source { snapshot -> synchronized(lock) { if(!closed) publish(mux.update(platform,snapshot)) } }
                        sources.add(child)
                        child.start()
                    } catch(_:Exception) { publish(mux.update(platform,CompanionChatSnapshot("error"))) }
                }
            }
        }
        override fun close() {
            val children=synchronized(lock) { closed=true; sources.toList().also { sources.clear() } }
            children.forEach { runCatching { it.close() } }
        }
    }
}
internal class StudioMultiChatDraft {
    val youtube=mutableStateOf(false)
    val youtubeVideo=mutableStateOf("")
    val youtubeKey=mutableStateOf("")
    val twitch=mutableStateOf(false)
    val twitchChannel=mutableStateOf("")
    val twitchLogin=mutableStateOf("")
    val twitchToken=mutableStateOf("")
    val kick=mutableStateOf(false)
    val kickUrl=mutableStateOf("")
    val kickToken=mutableStateOf("")
    fun enabled()=youtube.value||twitch.value||kick.value
    fun config():LiveChatConfig? {
        val configs=linkedMapOf<String,LiveChatConfig>()
        if(youtube.value) configs["YouTube"]=YouTubeChatConfig.parse(youtubeVideo.value,youtubeKey.value)?:return null
        if(twitch.value) configs["Twitch"]=TwitchChatConfig.parse(twitchChannel.value,twitchLogin.value,twitchToken.value)?:return null
        if(kick.value) configs["Kick"]=KickRelayConfig.parse(kickUrl.value,kickToken.value)?:return null
        return if(configs.isEmpty()) null else StudioMultiChatConfig(configs)
    }
    fun clear() {
        youtube.value=false;youtubeVideo.value="";youtubeKey.value=""
        twitch.value=false;twitchChannel.value="";twitchLogin.value="";twitchToken.value=""
        kick.value=false;kickUrl.value="";kickToken.value=""
    }
}
