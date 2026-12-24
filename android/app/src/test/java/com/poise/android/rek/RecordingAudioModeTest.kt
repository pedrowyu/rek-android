package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class RecordingAudioModeTest {
    @Test fun allSourceCombinationsRoundTrip() {
        for(mic in listOf(false,true)) for(device in listOf(false,true)){
            val mode=RecordingAudioMode.from(mic,device)
            assertEquals(mic,RecordingAudioMode.mic(mode))
            assertEquals(device,RecordingAudioMode.device(mode))
        }
    }
    @Test fun disablingMicrophoneNeverReenablesIt() {
        assertEquals("device",RecordingAudioMode.from(false,true))
        assertEquals("none",RecordingAudioMode.from(false,false))
        assertEquals("mic",RecordingAudioMode.from(true,false))
        assertEquals("mix",RecordingAudioMode.from(true,true))
    }
}
