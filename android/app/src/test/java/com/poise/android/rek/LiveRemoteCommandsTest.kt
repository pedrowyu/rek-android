package com.poise.android.rek
import org.junit.Assert.*
import org.junit.Test
import java.io.*
class LiveRemoteCommandsTest {
    @Test fun commandsAreLimitedToSafeCapabilities() {
        assertTrue("mute" in LiveRemoteCommands.ALL)
        assertEquals(LiveSceneKind.BREAK,LiveRemoteCommands.scene("scene:BREAK"))
        assertNull(LiveRemoteCommands.scene("scene:../../"))
        assertFalse("stop" in LiveRemoteCommands.ALL)
    }
    @Test fun wireResult() {
        val b = ByteArrayOutputStream()
        CompanionProtocol.writeControlResult(DataOutputStream(b),true)
        assertTrue(CompanionProtocol.readControlResult(DataInputStream(ByteArrayInputStream(b.toByteArray()))))
    }
    @Test fun twitchCredentialValidation() {
        assertNotNull(TwitchChatConfig.parse("#channel","user","a".repeat(30)))
        assertNull(TwitchChatConfig.parse("channel\r\nJOIN #other","user","a".repeat(30)))
        assertNull(TwitchChatConfig.parse("channel","user","a\r\nPASS x"))
    }
}
