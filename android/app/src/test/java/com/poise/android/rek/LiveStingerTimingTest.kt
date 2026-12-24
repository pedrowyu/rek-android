package com.poise.android.rek
import org.junit.Assert.*
import org.junit.Test
class LiveStingerTimingTest {
    @Test fun boundedVideoFrames() {
        assertEquals(4,LiveStingerTiming.frameCount(300))
        assertEquals(36,LiveStingerTiming.frameCount(3000))
        assertEquals(0,LiveStingerTiming.index(0f,36))
        assertEquals(35,LiveStingerTiming.index(1f,36))
        assertEquals(18,LiveStingerTiming.index(.5f,36))
        assertEquals(3000,LiveTransition.STINGER.duration(9999))
    }
    @Test(expected = IllegalArgumentException::class) fun rejectsLongVideo() {
        LiveStingerTiming.frameCount(3001)
    }
}
