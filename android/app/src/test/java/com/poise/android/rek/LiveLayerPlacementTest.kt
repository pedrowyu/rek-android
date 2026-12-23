package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class LiveLayerPlacementTest {
    @Test fun limitsAndInvalidNumbers() {
        val p = LiveLayerPlacement(-20f, 130f, 0f, Float.NaN, true).sanitized()
        assertEquals(0f,p.x,0f)
        assertEquals(100f,p.y,0f)
        assertEquals(10f,p.size,0f)
        assertEquals(100f,p.opacity,0f)
        assertTrue(p.keyGreen)
    }
}
