package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class StudioModelMotionTest {
    @Test fun optInAndCalibration() {
        val model=StudioLayer(source=StudioSource.AVATAR3D,name="Model",modelYaw=15f)
        val motion=AvatarMotion(.2f,-.1f,10f,1.2f,1000L)
        assertEquals(StudioModelMotion(15f,0f,0f,1f),StudioModelMotion.from(model,motion))
        val pose=StudioModelMotion.from(model.copy(modelTracking=true,modelMotionStrength=1f),motion)
        assertEquals(34f,pose.yaw,.001f)
        assertEquals(-7f,pose.pitch,.001f)
        assertEquals(10f,pose.roll,.001f)
        assertEquals(1.2f,pose.zoom,.001f)
    }
    @Test fun missingOrInvalidMotionIsSafe() {
        val model=StudioLayer(source=StudioSource.AVATAR3D,name="Model",modelTracking=true)
        assertEquals(StudioModelMotion(0f,0f,0f,1f),StudioModelMotion.from(model,AvatarMotion()))
        val pose=StudioModelMotion.from(model,AvatarMotion(Float.NaN,Float.POSITIVE_INFINITY,Float.NaN,Float.NaN,1L))
        assertEquals(StudioModelMotion(0f,0f,0f,1f),pose)
    }
}
