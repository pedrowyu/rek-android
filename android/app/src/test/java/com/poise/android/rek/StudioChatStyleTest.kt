package com.poise.android.rek
import org.junit.Assert.*
import org.junit.Test
class StudioChatStyleTest {
    @Test fun platformNamesNeverPrefixAuthorText() {
        val s=CompanionChatSnapshot("active",listOf(CompanionChatMessage("Ray","Hello","1","Kick")))
        assertEquals(listOf("Ray: Hello"),StudioChatRenderer.lines(s,5))
        assertTrue(StudioChatRenderer.rows(s,5,StudioChatStyle(filter="Twitch")).isEmpty())
        assertEquals(1,StudioChatRenderer.rows(s,5,StudioChatStyle(filter="Kick")).size)
    }
    @Test fun minimalPresetHasTransparentBackground() {
        assertEquals(0f,StudioChatStyle.fromPreset(StudioChatPreset.MINIMAL).backgroundOpacity,0f)
    }
}
