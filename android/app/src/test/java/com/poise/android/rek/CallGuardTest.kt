package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class CallGuardTest {
    @Test fun capturesAlreadyRunningAtStartDoNotTriggerYield() {
        val g = CallGuard()
        assertNull(g.evaluate(0, mapOf(7 to false), micOpen = true, enteredCall = false))
        assertNull(g.evaluate(250, mapOf(7 to false), micOpen = true, enteredCall = false))
    }

    @Test fun yieldsWhenCallAppOpensMicOrCallStarts() {
        val g = CallGuard(graceMs = 2500)
        g.evaluate(0, emptyMap(), true, false)
        assertEquals(1250L + 2500, g.evaluate(1250, mapOf(42 to false), micOpen = true, enteredCall = false))
        assertNull(g.evaluate(1500, mapOf(42 to false), micOpen = false, enteredCall = false))
        val h = CallGuard(graceMs = 2500)
        h.evaluate(0, emptyMap(), true, false)
        assertEquals(100L + 2500, h.evaluate(100, emptyMap(), micOpen = true, enteredCall = true))
    }

    @Test fun releasesWhenCallAppIsSilencedThenBlocksUntilCallEnds() {
        val g = CallGuard(stealBackoffMs = 10_000, maxSteals = 2)
        g.evaluate(0, mapOf(42 to false), true, false)
        assertEquals(10_100L, g.evaluate(100, mapOf(42 to true), true, false))
        assertEquals(20_200L, g.evaluate(10_200, mapOf(42 to true), true, false))
        assertEquals(Long.MAX_VALUE, g.evaluate(20_300, mapOf(42 to true), true, false))
        assertTrue(g.blocked)
        assertFalse(g.mayRelease(mapOf(42 to false)))
        assertTrue(g.mayRelease(emptyMap()))
        assertFalse(g.blocked)
    }

    @Test fun masterVolumeScalesMix() {
        assertEquals(5000, MixMath.sample(10000, 0, 1f, 1f, 0.5f).toInt())
        assertEquals(0, MixMath.sample(10000, 9000, 1f, 1f, 0f).toInt())
    }
}

class MicCoexistenceGuardTest {
    @Test fun ordinaryRecorderYieldsToGameEvenInNormalMode(){
        val g=MicCoexistenceGuard(false,1000)
        assertTrue(g.mayCapture(0,emptyMap(),false))
        assertFalse(g.mayCapture(100,mapOf(12 to false),false))
        assertFalse(g.mayCapture(20000,mapOf(12 to false),false))
        assertFalse(g.mayCapture(20100,emptyMap(),false))
        assertTrue(g.mayCapture(21100,emptyMap(),false))
    }
    @Test fun shellAllowsSharingOnlyIfGameIsNotSilenced(){
        val g=MicCoexistenceGuard(true,1000)
        assertTrue(g.mayCapture(0,emptyMap(),false))
        assertFalse(g.mayCapture(100,mapOf(12 to false),false))
        assertTrue(g.mayCapture(1100,mapOf(12 to false),false))
        assertFalse(g.mayCapture(1200,mapOf(12 to true),false))
        assertFalse(g.mayCapture(12000,mapOf(12 to false),false))
        assertFalse(g.mayCapture(13000,emptyMap(),false))
        assertTrue(g.mayCapture(14000,emptyMap(),false))
    }
    @Test fun alternateSourceOnlyOnceAndNeverWhenGameSilenced(){
        val g=MicCoexistenceGuard(true,1000)
        assertTrue(g.mayCapture(0,emptyMap(),false))
        assertFalse(g.mayCapture(100,mapOf(12 to false),true))
        assertTrue(g.mayCapture(1100,mapOf(12 to false),true))
        assertTrue(g.retrySelfSilenced(1200,mapOf(12 to false)))
        assertFalse(g.mayCapture(1200,mapOf(12 to false),true))
        assertTrue(g.mayCapture(2200,mapOf(12 to false),true))
        assertFalse(g.retrySelfSilenced(2300,mapOf(12 to false)))
        assertFalse(g.mayCapture(2400,mapOf(12 to true),true))
        assertFalse(g.retrySelfSilenced(2500,mapOf(12 to false)))
        assertFalse(MicCoexistenceGuard(true).retrySelfSilenced(0,null))
        assertFalse(MicCoexistenceGuard(true).retrySelfSilenced(0,mapOf(12 to true)))
    }
    @Test fun callAlreadyActiveAndHiddenSessionsAreProtected(){
        val g=MicCoexistenceGuard(true,1000)
        assertFalse(g.mayCapture(0,emptyMap(),true))
        assertFalse(g.mayCapture(20000,null,true))
        assertFalse(g.mayCapture(21000,null,false))
        assertFalse(g.mayCapture(22000,emptyMap(),false))
        assertTrue(g.mayCapture(23000,emptyMap(),false))
    }
}
