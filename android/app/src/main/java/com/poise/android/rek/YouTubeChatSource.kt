package com.poise.android.rek

import org.json.JSONObject
import java.net.URL
import java.net.URLEncoder
import java.io.ByteArrayOutputStream
import javax.net.ssl.HttpsURLConnection
import java.util.concurrent.atomic.AtomicBoolean

/** Official YouTube Data API, read-only public chats. Fixed HTTPS origin,
 * no redirects, no scraping, no posting and no disk cache. */
internal class YouTubeChatSource(private val config: YouTubeChatConfig,
    private val publish: (CompanionChatSnapshot) -> Unit) : LiveChatSource {
    private val closed = AtomicBoolean(false)
    @Volatile private var connection: HttpsURLConnection? = null
    private val worker = Thread({ run() },"REK YouTube chat")
    private val history = CompanionChatHistory()
    private class ApiFailure(val code: String) : Exception()

    override fun start() = worker.start()
    private fun status(code: String) { if (!closed.get()) publish(CompanionChatSnapshot(code)) }
    private fun encode(s: String) = URLEncoder.encode(s,"UTF-8")
    private fun request(method: String,query: String): JSONObject {
        check(!closed.get())
        val c = URL("https://www.googleapis.com/youtube/v3/"+method+"?"+query)
            .openConnection() as HttpsURLConnection
        connection = c
        try {
            check(!closed.get())
            c.instanceFollowRedirects = false
            c.connectTimeout = 8000
            c.readTimeout = 8000
            c.useCaches = false
            c.setRequestProperty("Accept","application/json")
            c.setRequestProperty("X-Goog-Api-Key",config.apiKey)
            val code = c.responseCode
            if (code != 200) {
                val reason = runCatching {
                    val data = c.errorStream?.use { readBounded(it,32768) }.orEmpty()
                    JSONObject(data).optJSONObject("error")?.optJSONArray("errors")
                        ?.optJSONObject(0)?.optString("reason").orEmpty()
                }.getOrDefault("")
                throw ApiFailure(when {
                    code == 429 || reason in setOf("quotaExceeded","dailyLimitExceeded","rateLimitExceeded","userRateLimitExceeded") -> "quota"
                    reason in setOf("liveChatEnded","liveChatDisabled") -> "ended"
                    else -> "error"
                })
            }
            return JSONObject(c.inputStream.use { readBounded(it,1024*1024) })
        } finally { c.disconnect(); connection = null }
    }
    private fun readBounded(input: java.io.InputStream,limit: Int): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            check(!closed.get())
            val n = input.read(buffer)
            if (n < 0) break
            require(output.size()+n <= limit)
            output.write(buffer,0,n)
        }
        return output.toString("UTF-8")
    }
    private fun run() {
        try {
            status("waiting")
            var chatId = ""
            repeat(8) { attempt ->
                if (closed.get()) return
                if (chatId.isEmpty()) {
                    val data = request("videos","part=liveStreamingDetails&id="+encode(config.videoId)+
                        "&fields="+encode("items(liveStreamingDetails(activeLiveChatId))"))
                    chatId = data.optJSONArray("items")?.optJSONObject(0)
                        ?.optJSONObject("liveStreamingDetails")?.optString("activeLiveChatId").orEmpty()
                    if (chatId.isEmpty() && attempt < 7) Thread.sleep(15000)
                }
            }
            if (chatId.isEmpty()) { status("ended"); return }
            var page = ""
            while (!closed.get()) {
                val fields = "nextPageToken,pollingIntervalMillis,offlineAt,items(id,snippet(type,displayMessage,messageDeletedDetails(deletedMessageId),userBannedDetails(bannedUserDetails(channelId)),authorChannelId),authorDetails(displayName,channelId))"
                val response = request("liveChat/messages","part=id,snippet,authorDetails&liveChatId="+encode(chatId)+
                    "&maxResults=200&fields="+encode(fields)+(if(page.isBlank()) "" else "&pageToken="+encode(page)))
                if (response.optString("offlineAt").isNotEmpty()) { status("ended"); return }
                val messages = response.optJSONArray("items")
                for (i in 0 until (messages?.length() ?: 0)) {
                    val item = messages?.optJSONObject(i) ?: continue
                    val snippet = item.optJSONObject("snippet") ?: continue
                    val author = item.optJSONObject("authorDetails")
                    when (snippet.optString("type")) {
                        "textMessageEvent","superChatEvent","superStickerEvent" -> history.add(
                            item.optString("id"),author?.optString("channelId").orEmpty(),
                            author?.optString("displayName").orEmpty(),snippet.optString("displayMessage"))
                        "messageDeletedEvent" -> history.delete(snippet.optJSONObject("messageDeletedDetails")
                            ?.optString("deletedMessageId").orEmpty())
                        "userBannedEvent" -> history.ban(snippet.optJSONObject("userBannedDetails")
                            ?.optJSONObject("bannedUserDetails")?.optString("channelId").orEmpty())
                        "tombstone" -> history.delete(item.optString("id"))
                    }
                }
                if (!closed.get()) publish(history.snapshot())
                page = response.optString("nextPageToken")
                if (page.isBlank()) { status("error"); return }
                Thread.sleep(maxOf(10000L,response.optLong("pollingIntervalMillis",15000L)))
            }
        } catch (e: ApiFailure) { status(e.code) }
        catch (_: Exception) { status("error") }
    }
    override fun close() {
        if (!closed.compareAndSet(false,true)) return
        runCatching { connection?.disconnect() }
        worker.interrupt()
    }
}
