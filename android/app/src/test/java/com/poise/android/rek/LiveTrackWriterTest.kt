package com.poise.android.rek
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LiveTrackWriterTest {
    @get:Rule val tmp = TemporaryFolder()
    @Test fun stereoDeviceAndMutedVoiceKeepAlignedWavLengths() {
        val root = tmp.newFolder()
        val writer = LiveTrackWriter(root,123,true,2,false) { fail("write") }
        writer.offerPlayback(floatArrayOf(.5f,.5f),byteArrayOf(1,2,3,4,5,6,7,8),true,false)
        assertTrue(writer.finish())
        val dir = File(root,"123")
        val voice = File(dir,"voice.wav").readBytes()
        val game = File(dir,"device.wav").readBytes()
        assertEquals(48,voice.size)
        assertEquals(52,game.size)
        assertEquals(2,ByteBuffer.wrap(game).order(ByteOrder.LITTLE_ENDIAN).getShort(22).toInt())
        assertTrue(voice.copyOfRange(44,48).all { it == 0.toByte() })
        assertTrue(File(dir,"complete").exists())
    }
}
