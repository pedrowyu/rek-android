package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class LiveDestinationTest {
    @Test fun validatesDestinationAndKey() {
        val d = LiveDestination.parse("rtmps://example.com:443/live/", "my-test-key")
        assertNotNull(d)
        assertTrue(d!!.secure)
        assertEquals("rtmps://example.com:443/live/my-test-key", d.publishUrl())
        assertFalse(d.toString().contains("my-test-key"))
        assertNull(LiveDestination.parse("https://example.com/live", "key"))
        assertNull(LiveDestination.parse("rtmps://user:pass@example.com/live", "key"))
        assertNull(LiveDestination.parse("rtmp://example.com/live?key=a", "key"))
        assertNull(LiveDestination.parse("rtmps://example.com/live", "a/b"))
        assertNull(LiveDestination.parse("rtmps://example.com/../live", "key"))
    }

    @Test fun certificateNamesDoNotMatchWrongHosts() {
        assertTrue(LiveTlsTrust.dnsMatches("live.example.com", "*.example.com"))
        assertTrue(LiveTlsTrust.dnsMatches("live.example.com", "live.example.com"))
        assertFalse(LiveTlsTrust.dnsMatches("a.b.example.com", "*.example.com"))
        assertFalse(LiveTlsTrust.dnsMatches("example.com.evil.com", "*.example.com"))
        assertFalse(LiveTlsTrust.dnsMatches("example.com", "*.example.com"))
        assertFalse(LiveTlsTrust.dnsMatches("example.com", "*.com"))
    }
}
