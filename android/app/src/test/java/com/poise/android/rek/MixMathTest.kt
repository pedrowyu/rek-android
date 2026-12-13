package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class MixMathTest {
    @Test fun muteSources() {
        assertEquals(0, MixMath.sample(15000, 15000, 0f, 0f).toInt())
        assertEquals(10000, MixMath.sample(10000, 9000, 1f, 0f).toInt())
        assertEquals(9000, MixMath.sample(10000, 9000, 0f, 1f).toInt())
    }
    @Test fun saturationDoesNotOverflow() {
        assertTrue(MixMath.sample(32767, 32767, 1f, 1f).toInt() in 29000..32767)
        assertTrue(MixMath.sample(-32767, -32767, 1f, 1f).toInt() in -32767..-29000)
    }
}

class DuckerTest {
    @Test fun lowersGameWhileVoiceIsActiveAndRestoresAfter() {
        val d = Ducker(48000, 6f)
        repeat(48000 / 2) { d.next(if (it % 2 == 0) 0.3f else -0.3f) }
        assertEquals(0.5f, d.gain, 0.03f)
        repeat(48000 * 2) { d.next(0f) }
        assertEquals(1f, d.gain, 0.02f)
    }
    @Test fun quietRoomNoiseDoesNotDuck() {
        val d = Ducker(48000, 9f)
        repeat(48000) { d.next(if (it % 2 == 0) 0.002f else -0.002f) }
        assertEquals(1f, d.gain, 0.001f)
    }
}
