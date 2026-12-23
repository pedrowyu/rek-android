package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class AvatarMotionTest {
    @Test fun calibrationAndBoundedMotion() {
        val c = AvatarMotionCalibration()
        assertNull(c.sample(.5f,.5f,0f,0f,100))
        assertEquals(AvatarMotion(at=100),c.sample(.5f,.5f,.2f,4f,100))
        val moved = c.sample(.9f,.1f,.8f,90f,300)!!
        assertEquals(.22f,moved.x,.001f)
        assertEquals(-.22f,moved.y,.001f)
        assertEquals(20f,moved.roll,.001f)
        assertEquals(1.2f,moved.scale,.001f)
        assertTrue(moved.valid(1000))
        assertFalse(moved.valid(1600))
        c.reset()
        assertEquals(AvatarMotion(at=1700),c.sample(.9f,.1f,.8f,90f,1700))
    }

    @Test fun smoothingAndStrengthAreBounded() {
        val motion = AvatarMotion().softened(AvatarMotion(.2f,-.2f,20f,1.2f,100),.5f)
        assertEquals(.1f,motion.x,.001f)
        assertEquals(10f,motion.roll,.001f)
        assertEquals(1.1f,motion.scale,.001f)
        assertEquals(.7f,LiveAvatarConfig(motionStrength=Float.NaN).sanitized().motionStrength,0f)
    }
}
