package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class StudioMediaAudioTest {
    @Test fun audioLoopsWithVideoAndPadsShortAudio() {
        val pcm=StudioPcm(shortArrayOf(16384,8192), 10000, 400)
        assertEquals(.5f,pcm.at(0),.0001f)
        assertEquals(.25f,pcm.at(100),.0001f)
        assertEquals(0f,pcm.at(200),.0001f)
        assertEquals(.5f,pcm.at(400),.0001f)
    }
    @Test fun mediaMixRespectsMasterGainAndMuteInAllRoutes() {
        val media=floatArrayOf(.5f)
        val stereo=ByteArray(4)
        LiveAudioMix.mix(stereo,null,1f,false,1f,false,.5f,false,media)
        assertEquals(.25f,LiveAudioMix.pcmAt(stereo,0),.001f)
        assertEquals(.25f,LiveAudioMix.pcmAt(stereo,2),.001f)
        val mono=ByteArray(2)
        LiveAudioMix.mono(mono,floatArrayOf(0f),1f,false,1f,false,media)
        assertEquals(.5f,LiveAudioMix.pcmAt(mono,0),.001f)
        ShellLiveMix.mix(stereo,null,null,null,1f,false,1f,false,1f,false,1f,true,media)
        assertEquals(0f,LiveAudioMix.pcmAt(stereo,0),.001f)
    }
    @Test fun multipleMediaTracksShareClock() {
        val pcm=StudioPcm(ShortArray(48000){8192},48000,1_000_000)
        val bank=StudioAudioBank(listOf(StudioAudioTrack(pcm,1f),StudioAudioTrack(pcm,.5f)),1_000_000_000L)
        assertEquals(.375f,bank.samples(480,1_020_000_000L)!![0],.001f)
    }
}
