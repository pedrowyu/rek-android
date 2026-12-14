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

    @Test fun mergeFillsSilencedBlocksFromTheOtherCapture() {
        val a = File.createTempFile("rek", ".wav"); val b = File.createTempFile("rek", ".wav"); val out = File.createTempFile("rek", ".wav")
        try {
            // primary: 30 ms voice, 20 ms silenced, 30 ms voice; secondary: steady 0.1 starting 10 ms earlier
            WavWriter(a, 48000).use { w -> w.write(FloatArray(1440) { 0.5f }); w.write(FloatArray(960)); w.write(FloatArray(1440) { 0.5f }) }
            WavWriter(b, 48000).use { w -> w.write(FloatArray(4800) { 0.1f }) }
            val start = WavFiles.mergeBest(a, 480, b, 0, out, 48000)
            assertEquals(0L, start)
            Mp4Audio.Pcm(out, 0, 0).use { p ->
                assertEquals(3277, p.at(100))           // before primary starts: secondary
                assertEquals(16384, p.at(480 + 100))    // primary voice
                assertEquals(3277, p.at(480 + 1440 + 100)) // silenced gap filled by secondary
                assertEquals(16384, p.at(480 + 2400 + 100))
            }
            assertEquals(1.0, WavFiles.liveRatio(out, 48000), 0.0)
        } finally { a.delete(); b.delete(); out.delete() }
    }
}
