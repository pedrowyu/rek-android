package com.poise.android.rek

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import java.util.concurrent.Executors

/**
 * One microphone AudioRecord that can be reopened with another safe source. Never changes the
 * audio mode, routing or volume, so the call app keeps its own microphone path untouched.
 */
class MicCapture(private val rate: Int, private val frameSize: Int, private val echoReduce: Boolean = true, private val noFx: Boolean = true) {
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var agcFx: AutomaticGainControl? = null
    var echoStatus = "-"; private set
    private val callbacks = Executors.newSingleThreadExecutor()
    var record: AudioRecord? = null
        private set
    var sourceName = "-"
        private set
    /** Silencing reported by AudioRecordingCallback; null until Android reports anything. */
    @Volatile var silencedByCallback: Boolean? = null
        private set
    private val callback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
            val id = record?.audioSessionId ?: return
            configs.firstOrNull { it.clientAudioSessionId == id }?.let { silencedByCallback = it.isClientSilenced }
        }
    }

    companion object {
        fun sourceId(name: String) = when (name) {
            "UNPROCESSED" -> MediaRecorder.AudioSource.UNPROCESSED
            "VOICE_RECOGNITION" -> MediaRecorder.AudioSource.VOICE_RECOGNITION
            "DEFAULT" -> MediaRecorder.AudioSource.DEFAULT
            "CAMCORDER" -> MediaRecorder.AudioSource.CAMCORDER
            "VOICE_COMMUNICATION" -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
            else -> MediaRecorder.AudioSource.MIC
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    /** @param preferred input device to share with the call app (only REK's own record is routed). */
    fun open(name: String, preferred: AudioDeviceInfo? = null) {
        close()
        // 16-bit PCM like Glip: the most widely shared input format (Beta 07 used float).
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(min > 0) { "No microphone buffer for $rate Hz" }
        val builder = AudioRecord.Builder().setAudioSource(sourceId(name)).setAudioFormat(AudioFormat.Builder()
            .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            // ~640 ms of headroom so DSP hiccups do not drop samples.
            .setBufferSizeInBytes(maxOf(min, frameSize * 64 * 2))
        // Explicitly non-private: REK must never pre-empt the call app's microphone.
        if (Build.VERSION.SDK_INT >= 30) builder.setPrivacySensitive(false)
        val r = builder.build()
        try {
            check(r.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord not initialized" }
            silencedByCallback = null
            r.registerAudioRecordingCallback(callbacks, callback)
            if (preferred != null) r.setPreferredDevice(preferred)
            r.startRecording()
            check(r.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "AudioRecord did not start" }
        } catch (e: Exception) {
            runCatching { r.unregisterAudioRecordingCallback(callback) }; r.release(); throw e
        }
        record = r; sourceName = name; preferredType = preferred?.type
        // Room echo/reverb + speaker bleed (video in background): Android AEC/NS on
        // REK's own session only; call app mic path untouched. UNPROCESSED skips effects.
        // Beta15 experimental: explicitly create AEC/NS/AGC on REK's session and disable
        // them (unless echoReduce wants AEC). Not creating them left HAL defaults for the
        // source (audio_effects.xml) and, in concurrent capture, the call app's highest-
        // priority preprocessing (Discord NS/AEC) on the shared input stream — the muffled
        // call mic. Creating disabled effects registers REK's own control on its session.
        echoStatus = if (!noFx && !echoReduce) "default" else try {
            fun <T : android.media.audiofx.AudioEffect> fx(available: Boolean, make: () -> T?, on: Boolean): T? =
                if (available) runCatching { make()?.apply { enabled = on } }.getOrNull() else null
            aec = fx(AcousticEchoCanceler.isAvailable(), { AcousticEchoCanceler.create(r.audioSessionId) }, echoReduce)
            ns = fx(NoiseSuppressor.isAvailable(), { NoiseSuppressor.create(r.audioSessionId) }, false)
            agcFx = fx(AutomaticGainControl.isAvailable(), { AutomaticGainControl.create(r.audioSessionId) }, false)
            "fx aec=${aec?.enabled} ns=${ns?.enabled} agc=${agcFx?.enabled} session=${r.audioSessionId}"
        } catch (e: Exception) { "unavailable" }
    }
    var preferredType: Int? = null
        private set

    private var scratch = ShortArray(0)
    fun read(buffer: FloatArray, offset: Int, length: Int): Int {
        val r = record ?: return AudioRecord.ERROR_INVALID_OPERATION
        if (scratch.size < length) scratch = ShortArray(length)
        val n = r.read(scratch, 0, length, AudioRecord.READ_NON_BLOCKING)
        for (i in 0 until n.coerceAtLeast(0)) buffer[offset + i] = scratch[i] / 32768f
        return n
    }

    fun configuration(): AudioRecordingConfiguration? = runCatching { record?.activeRecordingConfiguration }.getOrNull()

    /** Silenced if either the polled configuration or the callback says so. */
    fun silenced(): Boolean? = configuration()?.isClientSilenced ?: silencedByCallback

    fun close() {
        runCatching { aec?.release() }; runCatching { ns?.release() }; runCatching { agcFx?.release() }; aec = null; ns = null; agcFx = null
        val r = record ?: return
        record = null
        runCatching { r.unregisterAudioRecordingCallback(callback) }
        runCatching { r.stop() }; runCatching { r.release() }
    }

    fun shutdown() { close(); callbacks.shutdown() }
}

/** Avoid privacy-sensitive sources and device pinning when another app may need
 * the same microphone. This does not alter any other app's audio routing. */
internal fun safeCaptureSource(source:Int):Int=when(source){
    MediaRecorder.AudioSource.CAMCORDER,MediaRecorder.AudioSource.VOICE_COMMUNICATION->MediaRecorder.AudioSource.MIC
    else->source
}
internal fun safeCaptureName(source:String):String=when(source){
    "CAMCORDER","VOICE_COMMUNICATION"->"MIC"
    else->source
}
internal data class ExternalMicrophones(val others:Map<Int,Boolean>?,val inCall:Boolean,
                                      val communication:Boolean=false,val telephony:Boolean=false){
    val active get()=inCall||others?.isNotEmpty()==true
    val activity:Boolean? get()=if(active)true else if(others==null)null else false
}
internal fun externalMicrophones(manager:AudioManager,own:Set<Int>):ExternalMicrophones {
    val mode=runCatching{manager.mode}.getOrDefault(AudioManager.MODE_NORMAL)
    val inCall=mode==AudioManager.MODE_IN_COMMUNICATION||mode==AudioManager.MODE_IN_CALL
    val others=runCatching{
        manager.activeRecordingConfigurations.filter{it.clientAudioSessionId !in own && it.clientAudioSource in CallGuard.USER_SOURCES}
            .groupBy{it.clientAudioSessionId}.mapValues{(_,items)->items.any{it.isClientSilenced}}
    }.getOrNull()
    return ExternalMicrophones(others,inCall,mode==AudioManager.MODE_IN_COMMUNICATION,mode==AudioManager.MODE_IN_CALL)
}
