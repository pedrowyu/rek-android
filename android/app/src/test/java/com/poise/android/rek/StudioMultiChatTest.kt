package com.poise.android.rek
import org.junit.Assert.*
import org.junit.Test
class StudioMultiChatTest {
    @Test fun combinesAndPreservesDeletes(){
        val mux=StudioChatMux(setOf("YouTube","Twitch","Kick"))
        fun msg(text:String)=CompanionChatSnapshot("active",listOf(CompanionChatMessage("A",text,"1")))
        mux.update("YouTube",msg("yt"));mux.update("Twitch",msg("tw"))
        val combined=mux.update("Kick",msg("kick"))
        assertEquals(listOf("YouTube","Twitch","Kick"),combined.messages.map{it.platform})
        assertEquals(listOf("A: yt","A: tw","A: kick"),StudioChatRenderer.lines(combined,5))
        assertEquals(listOf("tw","kick"),mux.update("YouTube",CompanionChatSnapshot("active")).messages.map{it.text})
        assertEquals("active",mux.update("Kick",CompanionChatSnapshot("error")).status)
    }
    @Test fun relayRequiresHttps(){
        val token="a".repeat(40)
        assertNull(KickRelayConfig.parse("http://example.com/messages",token))
        assertNull(KickRelayConfig.parse("https://example.com/messages?token=abc",token))
        assertNotNull(KickRelayConfig.parse("https://example.com/messages",token))
    }
}
