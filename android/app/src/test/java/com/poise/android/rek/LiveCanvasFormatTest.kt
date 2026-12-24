package com.poise.android.rek

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveCanvasFormatTest {
    @Test fun landscapeAndPortraitIgnorePhysicalOrientation() {
        assertEquals(1280 to 720, VideoResolution.liveDimensions(1080,2400,720,"LANDSCAPE"))
        assertEquals(1080 to 1920, VideoResolution.liveDimensions(2400,1080,1080,"PORTRAIT"))
    }

    @Test fun autoMatchesExistingCapture() {
        assertEquals(VideoResolution.dimensions(1080,2400,720), VideoResolution.liveDimensions(1080,2400,720,"AUTO"))
        assertEquals("AUTO", VideoResolution.liveFormat("unknown"))
    }

    @Test fun encoderDimensionsAreEven() {
        val (w,h) = VideoResolution.liveDimensions(1080,2400,480,"LANDSCAPE")
        assertEquals(0, w % 2)
        assertEquals(480, h)
        assertEquals(h to w, VideoResolution.liveDimensions(2400,1080,480,"PORTRAIT"))
    }
}
