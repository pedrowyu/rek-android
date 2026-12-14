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
            val r = WavFiles.mergeBest(a, 480, b, 0, out, 48000)
            assertEquals(0L, r.start)
            assertEquals(4L, r.filledBlocks) // 1 block before primary, 2 silenced blocks, 1 after primary ends
            Mp4Audio.Pcm(out, 0, 0).use { p ->
                assertEquals(16384, p.at(480 + 100))                 // primary voice
                assertEquals(3277.0, p.at(480 + 1440 + 300).toDouble(), 2.0) // silenced gap filled by secondary
                assertEquals(16384, p.at(480 + 2400 + 100))
                assertTrue(kotlin.math.abs(p.at(480 + 1440)) < 200) // crossfade starts near zero, no click
            }
        } finally { a.delete(); b.delete(); out.delete() }
    }

    @Test fun lagEstimateFindsOffsetBetweenTwoCopies() {
        val rnd = java.util.Random(7)
        val src = FloatArray(96000) { if ((it / 2400) % 2 == 0) (rnd.nextGaussian() * 0.3).toFloat() else 0f }
        val shifted = FloatArray(96000) { val j = it - 600; if (j >= 0) src[j] * 0.5f else 0f } // b(t+600) = a(t)/2
        assertEquals(600.0, WavFiles.estimateLag(src, shifted, 7200).toDouble(), 12.0)
    }
}
