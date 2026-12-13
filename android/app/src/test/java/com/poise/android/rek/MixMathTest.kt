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
