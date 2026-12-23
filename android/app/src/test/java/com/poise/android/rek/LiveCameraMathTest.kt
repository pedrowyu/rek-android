package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class LiveCameraMathTest {
    @Test fun rotationIsNormalizedForEachLens() {
        assertEquals(90, LiveCameraMath.rotation(90,0,false))
        assertEquals(0, LiveCameraMath.rotation(90,90,false))
        assertEquals(270, LiveCameraMath.rotation(0,90,false))
        assertEquals(0, LiveCameraMath.rotation(270,90,true))
        assertEquals(180, LiveCameraMath.rotation(270,270,true))
    }
    @Test fun yuvClampsAndKeepsNeutralColors() {
        assertEquals(0xff000000.toInt(), LiveCameraMath.argb(16,128,128))
        assertEquals(0xffffffff.toInt(), LiveCameraMath.argb(235,128,128))
        val red = LiveCameraMath.argb(81,90,240)
        assertTrue((red shr 16 and 255) > 240)
        assertTrue((red shr 8 and 255) < 10)
        assertTrue((red and 255) < 10)
    }
}
