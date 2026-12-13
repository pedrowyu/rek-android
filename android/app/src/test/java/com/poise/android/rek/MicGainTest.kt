package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MicGainTest {
    @Test fun doublesAmplitudeAtSixDb() {
        val y = MicGain(6.0206f, false).process(floatArrayOf(0.1f, -0.1f))
        assertEquals(0.2f, y[0], 0.0001f)
        assertEquals(-0.2f, y[1], 0.0001f)
    }
    @Test fun limitsAndPreservesSilence() {
        assertTrue(MicGain(30f, false).process(floatArrayOf(0.7f)).first() <= 0.95f)
        assertEquals(0f, MicGain(30f, true).process(FloatArray(100)).first(), 0f)
    }
    @Test fun wavHeaderMatchesPayload() {
        val f = File.createTempFile("rek", ".wav")
        try {
            WavWriter(f, 48000).use { it.write(floatArrayOf(0f, 0.2f, -0.2f)) }
            val bytes = f.readBytes()
            assertEquals(50, bytes.size)
            assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
            assertEquals(6, ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(40))
        } finally { f.delete() }
    }
}
