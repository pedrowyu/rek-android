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
    @Test fun stereoMediaPreservesSeparateChannelsInBothMixers() {
        val pcm=StudioPcm(shortArrayOf(16384,-8192,8192,0),48000,1000,2)
        assertEquals(.5f,pcm.atChannel(0,0),.0001f)
        assertEquals(-.25f,pcm.atChannel(0,1),.0001f)
        assertEquals(.125f,pcm.at(0),.0001f)
        val bank=StudioAudioBank(listOf(StudioAudioTrack(pcm,1f)),1_000_000_000L)
        val media=bank.stereoSamples(1,1_000_020_834L)!!
        assertArrayEquals(floatArrayOf(.5f,-.25f),media,.0001f)
        val standard=ByteArray(4)
        LiveAudioMix.mix(standard,null,1f,false,1f,false,1f,false,media,mediaStereo=true)
        assertEquals(.5f,LiveAudioMix.pcmAt(standard,0),.0001f)
        assertEquals(-.25f,LiveAudioMix.pcmAt(standard,2),.0001f)
        val shell=ByteArray(4)
        ShellLiveMix.mix(shell,null,null,null,1f,false,1f,false,1f,false,1f,false,media,mediaStereo=true)
        assertArrayEquals(standard,shell)
        ShellLiveMix.mix(shell,null,null,null,1f,false,1f,false,1f,false,1f,true,media,mediaStereo=true)
        assertArrayEquals(ByteArray(4),shell)
    }
    @Test fun monoMediaIsCenteredInStereoOutput() {
        val pcm=StudioPcm(shortArrayOf(8192),48000,1000)
        val bank=StudioAudioBank(listOf(StudioAudioTrack(pcm,1f)),1_000_000_000L)
        assertArrayEquals(floatArrayOf(.25f,.25f),bank.stereoSamples(1,1_000_020_834L)!!,.0001f)
    }
}
