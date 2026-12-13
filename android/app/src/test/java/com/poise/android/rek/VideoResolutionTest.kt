package com.poise.android.rek

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoResolutionTest {
    @Test fun standardLandscape() {
        assertEquals(852 to 480, VideoResolution.dimensions(1920, 1080, 480))
        assertEquals(1280 to 720, VideoResolution.dimensions(1920, 1080, 720))
        assertEquals(1920 to 1080, VideoResolution.dimensions(1920, 1080, 1080))
        assertEquals(2560 to 1440, VideoResolution.dimensions(1920, 1080, 1440))
    }
    @Test fun tallDisplay() {
        assertEquals(480 to 1040, VideoResolution.dimensions(1080, 2340, 480))
        assertEquals(1080 to 2340, VideoResolution.dimensions(1080, 2340, 1080))
        assertEquals(3120 to 1440, VideoResolution.dimensions(2340, 1080, 1440))
        assertEquals(720 to 1560, VideoResolution.dimensions(1080, 2340, 720))
    }
}
