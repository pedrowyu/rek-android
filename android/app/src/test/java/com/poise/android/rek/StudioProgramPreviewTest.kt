package com.poise.android.rek

import android.graphics.Bitmap
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33])
class StudioProgramPreviewTest {
    @Test fun framesAreBoundToSessionVisibilityAndSubscribers() {
        val p=StudioProgramPreview
        val token=p.attach()
        p.setForeground(true)
        p.subscribe()
        val frame=Bitmap.createBitmap(2,2,Bitmap.Config.ARGB_8888)
        try {
            assertTrue(p.needsFrame(token))
            assertTrue(p.offer(token,frame))
            assertSame(frame,p.state.value)
            p.setForeground(false)
            assertNull(p.state.value)
            assertFalse(p.offer(token,frame))
            p.setForeground(true)
            val next=p.attach()
            assertFalse(p.offer(token,frame))
            assertTrue(p.offer(next,frame))
            p.detach(token)
            assertSame(frame,p.state.value)
            p.detach(next)
            assertNull(p.state.value)
        } finally {
            p.unsubscribe()
            p.setForeground(false)
            frame.recycle()
        }
    }
}
