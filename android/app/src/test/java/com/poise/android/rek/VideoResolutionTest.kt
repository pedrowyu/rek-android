package com.poise.android.rek

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoResolutionTest {
    @Test fun fixedOrientationUsesRequestedCanvasRegardlessOfCurrentScreen() {
        assertEquals(1080 to 2340, VideoResolution.recordingDimensions(2340,1080,1080,"PORTRAIT"))
        assertEquals(2340 to 1080, VideoResolution.recordingDimensions(1080,2340,1080,"LANDSCAPE"))
        assertEquals(720 to 1560, VideoResolution.recordingDimensions(1080,2340,720,"PORTRAIT"))
        assertEquals(1560 to 720, VideoResolution.recordingDimensions(2340,1080,720,"LANDSCAPE"))
    }
    @Test fun automaticAndLegacyStartKeepNativeOrientation() {
        assertEquals(1080 to 2340, VideoResolution.recordingDimensions(1080,2340,1080,"AUTO"))
        assertEquals(2340 to 1080, VideoResolution.recordingDimensions(2340,1080,1080,"AUTO"))
        assertEquals(2340 to 1080, VideoResolution.recordingDimensions(2340,1080,1080,"START"))
    }
    @Test fun orientationPreferenceMigration() {
        assertEquals("AUTO", VideoResolution.recordingFormat(null,true))
        assertEquals("START", VideoResolution.recordingFormat(null,false))
        assertEquals("PORTRAIT", VideoResolution.recordingFormat(null,false,"PORTRAIT"))
        assertEquals("LANDSCAPE", VideoResolution.recordingFormat("LANDSCAPE",true))
        assertEquals("AUTO", VideoResolution.recordingFormat("invalid",true))
    }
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
