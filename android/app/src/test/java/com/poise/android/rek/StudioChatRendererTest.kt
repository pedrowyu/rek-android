package com.poise.android.rek
import org.junit.Assert.*
import org.junit.Test

class StudioChatRendererTest {
    @Test fun onlyActiveLatestPublicMessagesAreDisplayed() {
        val snapshot=CompanionChatSnapshot("active",List(30) { CompanionChatMessage("User"+it,"Message "+it) })
        val lines=StudioChatRenderer.lines(snapshot,3)
        assertEquals(listOf("User27: Message 27","User28: Message 28","User29: Message 29"),lines)
        assertTrue(StudioChatRenderer.lines(snapshot.copy(status="off"),3).isEmpty())
        assertEquals(12,StudioChatRenderer.lines(snapshot,1000).size)
    }
    @Test fun controlCharactersAreRemoved() {
        val snapshot=CompanionChatSnapshot("active",listOf(CompanionChatMessage("A\u202E","hi\nthere")))
        assertEquals(listOf("A: hithere"),StudioChatRenderer.lines(snapshot,5))
    }
}
