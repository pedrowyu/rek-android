package com.poise.android.rek

internal data class CompanionChatMessage(val author: String,val text: String,val id: String = "",val platform: String = "")
internal data class CompanionChatSnapshot(val status: String,val messages: List<CompanionChatMessage> = emptyList()) {
    companion object {
        val STATUSES = setOf("off","waiting","active","ended","quota","error")
    }
}

internal interface LiveChatConfig {
    fun source(publish: (CompanionChatSnapshot) -> Unit): LiveChatSource
}
internal interface LiveChatSource : AutoCloseable {
    fun start()
    override fun close()
}

/** Public chat only. No generated toString containing credentials. */
internal class YouTubeChatConfig private constructor(val videoId: String,val apiKey: String) : LiveChatConfig {
    override fun source(publish: (CompanionChatSnapshot) -> Unit) = YouTubeChatSource(this,publish)
    companion object {
        fun parse(video: String,key: String): YouTubeChatConfig? {
            val id = video.trim()
            val cleanKey = key.trim()
            return if (id.matches(Regex("[A-Za-z0-9_-]{11}")) &&
                cleanKey.matches(Regex("[A-Za-z0-9_-]{20,128}"))) YouTubeChatConfig(id,cleanKey) else null
        }
    }
}

/** Bounded live-only history; provider IDs stay on the host. */
internal class CompanionChatHistory {
    private data class Item(val channel: String,val message: CompanionChatMessage)
    private val items = LinkedHashMap<String,Item>()
    private fun clean(s: String,limit: Int) = s.filter {
        !it.isISOControl() && it.code !in 0x202A..0x202E && it.code !in 0x2066..0x2069
    }.take(limit)
    fun add(id: String,channel: String,author: String,text: String) {
        if (id.isBlank() || id.length > 256 || id in items) return
        val safe = clean(text,500)
        if (safe.isBlank()) return
        items[id] = Item(channel.take(256),CompanionChatMessage(clean(author,80),safe,id))
        while (items.size > 30) items.remove(items.keys.first())
    }
    fun clear() { items.clear() }
    fun delete(id: String) { items.remove(id) }
    fun ban(channel: String) {
        if (channel.isNotBlank()) items.entries.removeAll { it.value.channel == channel }
    }
    fun snapshot() = CompanionChatSnapshot("active",items.values.map { it.message })
}

/** One-use, process-local authorization handoff. Never put chat credentials in
 * Intent extras, saved scenes, shared preferences or Companion packets. */
internal object StudioChatHandoff {
    private data class Entry(val token: String,val config: LiveChatConfig,val at: Long)
    private var entry: Entry?=null
    @Synchronized fun offer(config: LiveChatConfig?): String? {
        entry=null
        if(config==null) return null
        val token=java.util.UUID.randomUUID().toString()
        entry=Entry(token,config,android.os.SystemClock.elapsedRealtime())
        return token
    }
    @Synchronized fun take(token: String?): LiveChatConfig? {
        val current=entry ?: return null
        if(token!=current.token) return null
        entry=null
        return current.config.takeIf { android.os.SystemClock.elapsedRealtime()-current.at <= 60_000L }
    }
    @Synchronized fun discard(token: String?) { if(entry?.token==token) entry=null }
}
