package com.poise.android.rek

import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.io.BufferedReader
import java.io.InputStreamReader
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

internal class TwitchChatConfig private constructor(val channel: String,val login: String,val token: String) : LiveChatConfig {
    override fun source(publish: (CompanionChatSnapshot) -> Unit) = TwitchChatSource(this,publish)
    companion object {
        fun parse(channel: String,login: String,token: String): TwitchChatConfig? {
            val c = channel.trim().removePrefix("#").lowercase(Locale.ROOT)
            val l = login.trim().lowercase(Locale.ROOT)
            val k = token.trim().removePrefix("oauth:")
            val name = Regex("[a-z0-9_]{1,25}")
            return if (name.matches(c) && name.matches(l) && k.matches(Regex("[A-Za-z0-9]{20,200}")))
                TwitchChatConfig(c,l,k) else null
        }
    }
}

/** Official TLS IRC read-only interface. Never send PRIVMSG. */
internal class TwitchChatSource(private val config: TwitchChatConfig,
    private val publish: (CompanionChatSnapshot) -> Unit) : LiveChatSource {
    private val closed = AtomicBoolean(false)
    private val history = CompanionChatHistory()
    @Volatile private var socket: SSLSocket? = null
    @Volatile private var validation: HttpsURLConnection? = null
    private val thread = Thread({ run() },"REK Twitch chat")
    override fun start() = thread.start()
    private fun status(s: String) { if (!closed.get()) publish(CompanionChatSnapshot(s)) }
    private fun validate() {
        val c = URL("https://id.twitch.tv/oauth2/validate").openConnection() as HttpsURLConnection
        validation = c
        try {
            check(!closed.get())
            c.instanceFollowRedirects = false
            c.connectTimeout = 8000; c.readTimeout = 8000
            c.setRequestProperty("Authorization","OAuth "+config.token)
            require(c.responseCode == 200)
            val body = c.inputStream.bufferedReader().use { it.readText() }
            require(body.length < 65536)
            val result = JSONObject(body)
            require(result.optString("login").equals(config.login,true))
            val scopes = result.optJSONArray("scopes") ?: error("scope")
            require((0 until scopes.length()).any { scopes.optString(it) == "chat:read" })
            require(result.optLong("expires_in",0) > 0)
        } finally { c.disconnect(); validation = null }
    }
    private fun run() {
        try {
            status("waiting")
            validate()
            val host = "irc.chat.twitch.tv"
            val s = SSLSocketFactory.getDefault().createSocket() as SSLSocket
            socket = s
            check(!closed.get())
            s.sslParameters = s.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            s.connect(InetSocketAddress(host,6697),8000)
            s.soTimeout = 15000
            s.startHandshake()
            val input = BufferedReader(InputStreamReader(s.inputStream,Charsets.UTF_8))
            val out = s.outputStream
            fun send(line: String) { out.write((line+"\r\n").toByteArray(Charsets.UTF_8)); out.flush() }
            send("CAP REQ :twitch.tv/tags twitch.tv/commands")
            send("PASS oauth:"+config.token)
            send("NICK "+config.login)
            send("JOIN #"+config.channel)
            var lastValidate = android.os.SystemClock.elapsedRealtime()
            var lastMessage = lastValidate
            var lastPublish = 0L
            var dirty = false
            var connected = false
            while (!closed.get()) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now-lastValidate >= 3600000L) { validate(); lastValidate = now }
                if (now-lastMessage > 300000L) error("timeout")
                if (dirty && now-lastPublish >= 250L) {
                    publish(history.snapshot()); dirty = false; lastPublish = now
                }
                val line = try { input.readLine() ?: break } catch (_: SocketTimeoutException) { continue }
                require(line.length <= 16384)
                lastMessage = now
                if (line.startsWith("PING ")) { send("PONG "+line.substringAfter(" ")); continue }
                val tags = if (line.startsWith("@")) line.substringBefore(' ').drop(1).split(';')
                    .associate { it.substringBefore('=') to it.substringAfter('=',"") } else emptyMap()
                val rest = if (line.startsWith("@")) line.substringAfter(' ') else line
                val prefix = if (rest.startsWith(":")) rest.substringBefore(' ').drop(1) else ""
                val commandLine = if (rest.startsWith(":")) rest.substringAfter(' ') else rest
                val cmd = commandLine.substringBefore(' ')
                val params = commandLine.substringAfter(' ',"")
                when (cmd) {
                    "001" -> { connected = true; publish(history.snapshot()) }
                    "NOTICE" -> if (!connected || tags["msg-id"] in setOf("msg_channel_suspended","msg_banned","msg_requires_verified_phone_number")) error("notice")
                    "RECONNECT" -> break
                    "PRIVMSG" -> if (connected && params.substringBefore(' ') == "#"+config.channel) {
                        history.add(tags["id"].orEmpty(),tags["user-id"].orEmpty(),tags["display-name"]?.takeIf { it.isNotBlank() } ?: prefix.substringBefore('!'),
                            params.substringAfter(" :",""))
                        dirty = true
                    }
                    "CLEARMSG" -> { history.delete(tags["target-msg-id"].orEmpty()); dirty = true }
                    "CLEARCHAT" -> { val id = tags["target-user-id"]; if (id.isNullOrBlank()) history.clear() else history.ban(id); dirty = true }
                }
            }
            status("ended")
        } catch (_: Exception) { status("error") }
        finally { runCatching { socket?.close() }; socket = null }
    }
    override fun close() {
        if (!closed.compareAndSet(false,true)) return
        runCatching { socket?.close() }
        runCatching { validation?.disconnect() }
        thread.interrupt()
    }
}
