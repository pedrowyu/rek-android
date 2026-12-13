package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavFilesTest {
    @Test fun placeholderAppendAndPatchMakeAValidWav() {
        val f = File.createTempFile("rek", ".wav")
        try {
            WavFiles.placeholder(f)
            val pcm = ByteBuffer.allocate(4800 * 2).order(ByteOrder.LITTLE_ENDIAN)
            repeat(2400) { pcm.putShort(0) }
            repeat(2400) { pcm.putShort(1000) }
            f.appendBytes(pcm.array())
            WavFiles.patch(f, 48000)
            val header = ByteBuffer.wrap(f.readBytes(), 0, 44).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(48000, header.getInt(24))
            assertEquals(9600, header.getInt(40))
            assertEquals(4800L, WavFiles.samples(f))
            assertEquals(0.5, WavFiles.liveRatio(f, 48000), 0.01)
            val p = Mp4Audio.Pcm(f, 0, 0)
            p.use { assertEquals(1000, it.at(4000)) }
        } finally { f.delete() }
    }

    @Test fun silentTrackHasNoLiveAudio() {
        val f = File.createTempFile("rek", ".wav")
        try {
            WavWriter(f, 48000).use { it.write(FloatArray(48000)) }
            assertEquals(0.0, WavFiles.liveRatio(f, 48000), 0.0)
            assertEquals(0.0, WavFiles.liveRatio(null, 48000), 0.0)
        } finally { f.delete() }
    }
}
