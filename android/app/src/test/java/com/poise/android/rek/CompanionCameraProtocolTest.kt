package com.poise.android.rek

import java.io.*
import org.junit.Assert.*
import org.junit.Test

class CompanionCameraProtocolTest {
    @Test fun frameRoundTrip() {
        val bytes = byteArrayOf(0xff.toByte(),0xd8.toByte(),0xff.toByte(),0xd9.toByte())
        val buffer = ByteArrayOutputStream()
        CompanionProtocol.writeJpeg(DataOutputStream(buffer),bytes)
        val input = DataInputStream(ByteArrayInputStream(buffer.toByteArray()))
        assertEquals(CompanionProtocol.CAMERA_FRAME,input.readUnsignedByte())
        assertArrayEquals(bytes,CompanionProtocol.readJpeg(input))
    }

    @Test fun rejectsOversizedBeforeAllocating() {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).writeInt(CompanionProtocol.MAX_JPEG+1)
        assertThrows(IllegalArgumentException::class.java) {
            CompanionProtocol.readJpeg(DataInputStream(ByteArrayInputStream(buffer.toByteArray())))
        }
    }

    @Test fun rejectsInvalidHeader() {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).apply { writeInt(4);writeInt(0) }
        assertThrows(IllegalArgumentException::class.java) {
            CompanionProtocol.readJpeg(DataInputStream(ByteArrayInputStream(buffer.toByteArray())))
        }
    }
}
