package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class StudioFramingTest {
    private fun eq(a:Float,b:Float)=assertEquals(a,b,.0001f)
    @Test fun matchingPortraitUsesEntireCanvas(){
        val plan=StudioFraming.capturePlan(720,1280,1080,1920,StudioCaptureLayout(),true)
        eq(1f,plan.input.w);eq(1f,plan.input.h);eq(1f,plan.target.w);eq(1f,plan.target.h)
    }
    @Test fun fitPreservesPortraitInLandscapeWithoutRotating(){
        val plan=StudioFraming.capturePlan(1280,720,1080,1920,StudioCaptureLayout(),true)
        eq(.31640625f,plan.input.w);eq(1f,plan.input.h)
        assertEquals(plan.input,plan.target);assertEquals(0,plan.rotation)
    }
    @Test fun fillAndStretchRemoveInputPadding(){
        val fill=StudioFraming.capturePlan(1280,720,1080,1920,StudioCaptureLayout(mode=StudioScaleMode.FILL),true)
        val stretch=StudioFraming.capturePlan(1280,720,1080,1920,StudioCaptureLayout(mode=StudioScaleMode.STRETCH),true)
        assertEquals(StudioFraming.full,fill.target);assertEquals(StudioFraming.full,stretch.target)
        eq(.31640625f,fill.crop.h);eq(1f,fill.crop.w)
        assertEquals(StudioFraming.full,stretch.crop)
        assertEquals(fill.input,stretch.input)
    }
    @Test fun manualRotationAndIndependentDimensions(){
        val rect=StudioRect(.2f,.1f,.5f,.8f)
        val p=StudioFraming.capturePlan(1280,720,1080,1920,StudioCaptureLayout(rect,StudioScaleMode.STRETCH,90),true)
        assertEquals(rect,p.target);assertEquals(90,p.rotation)
        assertEquals(StudioFraming.full,p.crop)
        val rotated=StudioFraming.capturePlan(1280,720,1080,1920,StudioCaptureLayout(rotation=90),true)
        eq(1f,rotated.target.w);eq(1f,rotated.target.h)
    }
    @Test fun squareOutputAndLegacyMode(){
        assertEquals(720 to 720,VideoResolution.liveDimensions(1080,2400,720,"SQUARE"))
        assertEquals("SQUARE",VideoResolution.liveFormat("SQUARE"))
        val p=StudioFraming.capturePlan(1280,720,1080,1920,StudioCaptureLayout(),false)
        assertEquals(StudioFraming.full,p.input)
    }
}
