package com.poise.android.rek
import java.io.*
import org.junit.Assert.*
import org.junit.Test

class CompanionProgramProtocolTest {
    @Test fun programFrameAndEmptyRoundTrip() {
        val jpeg = byteArrayOf(0xff.toByte(),0xd8.toByte(),0xff.toByte(),0xd9.toByte())
        val buffer = ByteArrayOutputStream()
        val output = DataOutputStream(buffer)
        CompanionProtocol.writeProgram(output,jpeg)
        CompanionProtocol.writeProgram(output,null)
        val input = DataInputStream(ByteArrayInputStream(buffer.toByteArray()))
        assertEquals(CompanionProtocol.PROGRAM_FRAME,input.readUnsignedByte())
        assertArrayEquals(jpeg,CompanionProtocol.readJpeg(input))
        assertEquals(CompanionProtocol.PROGRAM_EMPTY,input.readUnsignedByte())
    }
}
