package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class CallDiagnosticTest {
    @Test fun reportsSilencingAndLevels() {
        val d = CallDiagnostic()
        d.observe(-40f,-20f,480)
        d.observeSystem(3,true,3,-30f)
        d.observeSystem(3,null,null,null)
        val report = d.report("Test",36,1,"Off",12f,48000,1,"Saved",true,"Capturing")
        assertTrue(report.contains("input: -40.0 dBFS"))
        assertTrue(report.contains("output: -20.0 dBFS"))
        assertTrue(report.contains("1 / 2 (unknown: 1)"))
    }
}
