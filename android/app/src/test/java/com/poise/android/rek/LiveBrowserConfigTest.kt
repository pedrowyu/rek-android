package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class LiveBrowserConfigTest {
    @Test fun acceptsHttpsWidgetAndBoundsLayout() {
        val c = LiveBrowserConfig.parse("https://example.com/widget?token=secret", 120f, Float.NaN, 3f, true)!!
        assertEquals("example.com", c.host)
        assertEquals(100f, c.x, 0f)
        assertEquals(0f, c.y, 0f)
        assertEquals(10f, c.size, 0f)
        assertTrue(c.keyGreen)
        assertFalse(c.toString().contains("secret"))
    }
    @Test fun rejectsUnsafeDestinations() {
        listOf("http://example.com/widget", "file:///tmp/test", "javascript:alert(1)",
            "https://user:pass@example.com/widget", "https://example.com:8080/widget",
            "https://example.com/a b", "https://example.com/\nfoo").forEach {
            assertNull(it, LiveBrowserConfig.parse(it))
        }
    }
}
