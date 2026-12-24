package com.poise.android.rek

/** Common microphone and playback preferences for both local recording engines. */
internal object RecordingAudioMode {
    fun from(mic:Boolean,device:Boolean):String=when {
        mic&&device -> "mix"
        mic -> "mic"
        device -> "device"
        else -> "none"
    }
    fun mic(mode:String)=mode=="mix"||mode=="mic"
    fun device(mode:String)=mode=="mix"||mode=="device"
}
