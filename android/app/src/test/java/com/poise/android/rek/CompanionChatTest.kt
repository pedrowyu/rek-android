package com.poise.android.rek
import java.io.*
import org.junit.Assert.*
import org.junit.Test

class CompanionChatTest {
    @Test fun boundedHistoryDeduplicationAndDeletion() {
        val h = CompanionChatHistory()
        repeat(40) { h.add(it.toString(),"u","Name","message "+it) }
        assertEquals(30,h.snapshot().messages.size)
        assertEquals("message 10",h.snapshot().messages.first().text)
        h.add("39","u","Name","duplicate")
        assertEquals("message 39",h.snapshot().messages.last().text)
        h.delete("39")
        assertEquals(29,h.snapshot().messages.size)
        h.ban("u")
        assertTrue(h.snapshot().messages.isEmpty())
    }
    @Test fun snapshotRoundTrip() {
        val snap = CompanionChatSnapshot("active",listOf(CompanionChatMessage("Name","hello")))
        val output = ByteArrayOutputStream()
        CompanionProtocol.writeChat(DataOutputStream(output),snap)
        assertEquals(snap,CompanionProtocol.readChat(DataInputStream(ByteArrayInputStream(output.toByteArray()))))
    }
    @Test fun credentialsAreValidatedWithoutNetwork() {
        assertNull(YouTubeChatConfig.parse("https://example.com","invalid"))
        assertNotNull(YouTubeChatConfig.parse("abcdefghijk","a".repeat(32)))
    }
}
