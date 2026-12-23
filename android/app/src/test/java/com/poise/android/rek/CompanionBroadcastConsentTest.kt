package com.poise.android.rek

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.*
import org.junit.Test

class CompanionBroadcastConsentTest {
    @Test fun onlyExplicitPermissionUsesLiveFrame() {
        val jpeg = byteArrayOf(0xff.toByte(),0xd8.toByte(),0xff.toByte(),0xd9.toByte())
        fun header(allow: Boolean): Int {
            val buffer = ByteArrayOutputStream()
            CompanionProtocol.writeJpeg(DataOutputStream(buffer),jpeg,allow)
            return buffer.toByteArray()[0].toInt() and 255
        }
        assertEquals(CompanionProtocol.CAMERA_FRAME,header(false))
        assertEquals(CompanionProtocol.CAMERA_LIVE_FRAME,header(true))
        assertFalse(CompanionCameraFrame(jpeg,0L).broadcastAllowed)
    }
}
