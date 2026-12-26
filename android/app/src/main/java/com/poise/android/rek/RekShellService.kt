package com.poise.android.rek

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.os.Binder
import android.os.Build
import android.os.Process
import android.os.SystemClock
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/**
 * Runs inside Shizuku's user-service process with ADB shell identity (uid 2000), which the user
 * grants explicitly by starting Shizuku through Wireless debugging. The AOSP Shell package holds
 * CAPTURE_AUDIO_OUTPUT, RECORD_BACKGROUND_AUDIO and MODIFY_AUDIO_ROUTING, and since Android 14 the
 * shell may capture USAGE_VOICE_COMMUNICATION playback. That allows:
 *  - the user's microphone during a call (CAPTURE_AUDIO_OUTPUT bypasses the concurrent-capture
 *    restriction), with a non-privacy-sensitive source so the call app keeps its microphone;
 *  - call + game + media playback through an AudioPolicy loopback that keeps playing on the device.
 *    On Android 14+ the policy carries two loopback mixes (call-only and game/media) so the mixer
 *    gets separate channels; any failure in that split falls back to the single combined mix.
 *
 * The AudioPolicy and shell-context technique follows scrcpy (Apache License 2.0,
 * https://github.com/Genymobile/scrcpy, server/.../audio/AudioPlaybackCapture.java and FakeContext.java).
 * Nothing here changes routing, volume or what other participants hear.
 */
class RekShellService() : IRekShell.Stub() {
    private var base: Context? = null
    constructor(context: Context) : this() { base = context }

    private val log = mutableListOf<String>()
    private var ctx: Context? = null
    private var mic: ShellStream? = null
    /** Beta16 stream 3: second mic pinned to builtin (beta10 call sound), dual mode only. */
    private var micPin: ShellStream? = null
    private var micMode = 0
    /** Stream 1: call-only when [splitInternal], combined call+game+media otherwise. */
    private var call: ShellStream? = null
    /** Stream 2: game/media only; non-null only when [splitInternal]. */
    private var game: ShellStream? = null
    private var splitInternal = false
    private var micFx = "n/a"
    private var micFxEffects = listOf<AudioEffect>()
    private var policy: Any? = null
    private var policyClass: Class<*>? = null
    private val queues = arrayOf(ByteQueue(), ByteQueue(), ByteQueue(), ByteQueue())

    private fun note(text: String) { synchronized(log) { if (log.size < 30) log.add(text.replace(';', ',').replace('=', ':')) } }

    /**
     * Beta 11 on the A54: the call loopback failed with "null cannot be cast to AudioRecord" because
     * start() runs on a Binder thread called by the REK app, so AudioPolicy checked the *app's*
     * MODIFY_AUDIO_ROUTING permission (Binder.getCallingUid) instead of the shell's. Every call that
     * touches audio policy now clears the calling identity first.
     */
    private inline fun <T> asShell(block: () -> T): T {
        val token = Binder.clearCallingIdentity()
        try { return block() } finally { Binder.restoreCallingIdentity(token) }
    }

    @Synchronized
    override fun start(micSource: Int, rate: Int, wantMic: Boolean, wantCall: Boolean): String = asShell { startAsShell(micSource, rate, wantMic, wantCall) }

    private fun startAsShell(micSource: Int, rate: Int, wantMic: Boolean, wantCall: Boolean): String {
        stopStreams()
        queues.forEach { it.clear() }
        voiceCommunication = false
        val context = try { ctx ?: ShellEnv.prepare(base, ::note).also { ctx = it } }
            catch (t: Throwable) { return "ok=0;envError=${describe(t)};uid=${Process.myUid()};split=0;gameStartNs=0" }
        var micError = ""
        var callError = ""
        var splitError = ""
        // Beta16 mic modes encoded in micSource: +0 solo (beta9 unpinned), +1000 noFx
        // experimental (beta15, worsened call), +2000 dual (solo stream0 + pinned stream3),
        // +3000 pinned only (beta10). Dual/pinned replicate beta9/beta10 exactly: no noFx.
        micMode = micSource / 1000
        val noFx = micMode == 1
        val realSource = micSource % 1000
        if (wantMic) {
            try {
                val safeSource=safeCaptureSource(realSource)
                val manager=context.getSystemService(AudioManager::class.java)
                val smart=micMode==5
                // Use only the permissions already granted to this service.
                fun granted(permission:String)=runCatching{
                    context.checkPermission(permission,Process.myPid(),Process.myUid())==android.content.pm.PackageManager.PERMISSION_GRANTED
                }.getOrDefault(false)
                val recordGrant=granted("android.permission.RECORD_AUDIO")
                val captureGrant=granted("android.permission.CAPTURE_AUDIO_OUTPUT")
                val smartShare=smart&&Process.myUid()==2000&&recordGrant&&captureGrant
                if(smart)note("Smart Mic authorization: record=$recordGrant capture=$captureGrant coexistence=$smartShare")
                val factory={micRecord(context,safeSource,rate,pinBuiltin=false)}
                val alternate=if(safeSource==android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION) android.media.MediaRecorder.AudioSource.MIC else android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION
                val alternateFactory={micRecord(context,alternate,rate,pinBuiltin=false)}
                val record=factory()
                micFx = if (noFx) disableHalEffects(record) else "default"
                note("mic source=$safeSource mode=$micMode fx=$micFx session=${record.audioSessionId}")
                mic = ShellStream("mic",record,queues[0],1,rate,manager,factory,alternateFactory,::note,smart,smartShare).also{
                    try{it.start()}catch(t:Throwable){it.stop();throw t}
                }
            } catch (t: Throwable) { micError = describe(t) }
            if (micMode == 2 && mic != null) {
                try {
                    val pin = micRecord(context, realSource, rate, pinBuiltin = true)
                    micPin = ShellStream("micPin", pin, queues[3], 1, rate).also { it.start() }
                    note("dual pinned mic started routed=${micPin?.routedType()}")
                } catch (t: Throwable) { note("dual pinned mic failed: ${describe(t)}; solo only") }
            }
        }
        if (wantCall) {
            // Split first (Android 14+): one policy, two loopback mixes. Any failure before
            // both streams are recording unregisters the policy and falls back to the exact
            // combined path below; a half-split state is never reported or left running.
            if (Build.VERSION.SDK_INT >= 34) {
                try {
                    val (callRec, gameRec) = splitRecords(context, rate)
                    try {
                        call = startStream("call", callRec, queues[1], rate)
                        game = startStream("game", gameRec, queues[2], rate)
                    } catch (t: Throwable) {
                        call?.stop(); call = null
                        game?.stop(); game = null
                        unregisterPolicy()
                        queues[1].clear(); queues[2].clear()
                        throw t
                    }
                    splitInternal = true
                    voiceCommunication = true
                } catch (t: Throwable) {
                    splitError = describe(t)
                    note("split call/game loopback failed: $splitError; falling back to combined")
                    // splitRecords/startStream cleanup already unregistered; enforce it anyway
                    // so the combined policy never registers alongside a leaked split policy.
                    call?.stop(); call = null
                    game?.stop(); game = null
                    splitInternal = false
                    unregisterPolicy()
                    queues[1].clear(); queues[2].clear()
                }
            } else {
                splitError = "split needs Android 14+ (sdk ${Build.VERSION.SDK_INT})"
            }
            if (!splitInternal) {
                try {
                    val record = callRecord(context, rate)
                    call = startStream("call", record, queues[1], rate)
                } catch (t: Throwable) { callError = describe(t); call = null; unregisterPolicy() }
            }
        }
        return "ok=${if (mic != null || call != null) 1 else 0};uid=${Process.myUid()};sdk=${Build.VERSION.SDK_INT}" +
            ";micStartNs=${mic?.startNs ?: 0};callStartNs=${call?.startNs ?: 0};gameStartNs=${game?.startNs ?: 0}" +
            ";split=${if (splitInternal) 1 else 0};splitError=$splitError" +
            ";micError=$micError;callError=$callError;voiceComm=${voiceCommunication};micFx=$micFx;micRouted=${mic?.routedType() ?: -1}" +
            ";micMode=$micMode;dualMicStartNs=${micPin?.startNs ?: 0};pinRouted=${micPin?.routedType() ?: -1}"
    }

    /** Starts a stream, releasing its record if startRecording or the state check fails. */
    private fun startStream(name: String, record: AudioRecord, queue: ByteQueue, rate: Int): ShellStream {
        val stream = ShellStream(name, record, queue, 2, rate)
        try { stream.start() } catch (t: Throwable) { runCatching { stream.stop() }; throw t }
        return stream
    }

    @Synchronized override fun stop(): String = asShell { stopAsShell() }

    private fun stopAsShell(): String {
        val summary = "micSamples=${mic?.samples ?: 0};callSamples=${call?.samples ?: 0};gameSamples=${game?.samples ?: 0}" +
            ";split=${if (splitInternal) 1 else 0}" +
            ";micPadMs=${mic?.paddedMs() ?: 0};callPadMs=${call?.paddedMs() ?: 0};gamePadMs=${game?.paddedMs() ?: 0}" +
            ";micErr=${mic?.error ?: ""};callErr=${call?.error ?: ""};gameErr=${game?.error ?: ""}" +
            ";callSignal=${call?.hadSignal ?: false};gameSignal=${game?.hadSignal ?: false}" +
            ";micDropped=${queues[0].dropped};callDropped=${queues[1].dropped};gameDropped=${queues[2].dropped};micRouted=${mic?.routedType() ?: -1};micFx=$micFx;pinSamples=${micPin?.samples ?: 0};pinRouted=${micPin?.routedType() ?: -1};micMode=$micMode"
        stopStreams()
        return summary + ";log=" + synchronized(log) { log.joinToString(" | ") }
    }

    override fun status(): String = String.format(Locale.US,
        "micDb=%.1f;callDb=%.1f;gameDb=%.1f;mic=%b;call=%b;game=%b;split=%b;micRouted=%d;micFx=%s;pinDb=%.1f;pin=%b;pinRouted=%d;micMode=%d",
        mic?.lastDb ?: -120f, call?.lastDb ?: -120f, game?.lastDb ?: -120f,
        mic != null, call != null, game != null, splitInternal, mic?.routedType() ?: -1, micFx,
        micPin?.lastDb ?: -120f, micPin != null, micPin?.routedType() ?: -1, micMode) +
        ";micProtected=${mic?.protectingCall?:false};micYields=${mic?.guardYields?:0};micPadMs=${mic?.paddedMs()?:0};micSilenced=${mic?.lastSilenced?: "unknown"};micGuardReason=${mic?.guardReason.orEmpty()};micCommunication=${mic?.communicationActive?:false}"

    override fun read(stream: Int, maxBytes: Int): ByteArray = queues.getOrNull(stream)?.drain(maxBytes) ?: ByteArray(0)

    override fun setPaused(paused: Boolean) { mic?.setPaused(paused); micPin?.setPaused(paused); call?.setPaused(paused); game?.setPaused(paused) }
    override fun setMicMuted(muted: Boolean) { mic?.muted = muted; micPin?.muted = muted }

    override fun destroy() { runCatching { stop() }; exitProcess(0) }

    private fun stopStreams() {
        mic?.stop(); mic = null
        micPin?.stop(); micPin = null
        micFxEffects.forEach { runCatching { it.release() } }; micFxEffects = emptyList()
        call?.stop(); call = null
        game?.stop(); game = null
        splitInternal = false
        unregisterPolicy()
    }

    private fun describe(t: Throwable): String {
        val root = generateSequence(t) { it.cause }.last()
        return (root.javaClass.simpleName + ": " + (root.message ?: "")).take(160).replace(';', ',').replace('=', ':')
    }

    /**
     * Beta15 experimental: explicitly create AEC/NS/AGC on the shell mic session and disable
     * them, registering shell control instead of inheriting HAL source defaults / the call
     * app's preprocessing on the shared concurrent input stream. Effects kept alive until stop.
     */
    private fun disableHalEffects(record: AudioRecord): String {
        val made = mutableListOf<AudioEffect>()
        fun <T : AudioEffect> fx(available: Boolean, make: () -> T?): String {
            if (!available) return "n/a"
            val e = runCatching { make()?.apply { enabled = false } }.getOrNull() ?: return "fail"
            made += e; return if (e.enabled) "ON!" else "off"
        }
        val s = "aec:" + fx(AcousticEchoCanceler.isAvailable()) { AcousticEchoCanceler.create(record.audioSessionId) } +
            ",ns:" + fx(NoiseSuppressor.isAvailable()) { NoiseSuppressor.create(record.audioSessionId) } +
            ",agc:" + fx(AutomaticGainControl.isAvailable()) { AutomaticGainControl.create(record.audioSessionId) }
        micFxEffects = made
        return s
    }

    @SuppressLint("MissingPermission")
    private fun micRecord(context: Context, source: Int, rate: Int, pinBuiltin: Boolean = false): AudioRecord {
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val builder = AudioRecord.Builder().setAudioSource(source)
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
            .setBufferSizeInBytes(maxOf(min * 4, rate))
        if (Build.VERSION.SDK_INT >= 31) builder.setContext(context)
        if (Build.VERSION.SDK_INT >= 30) builder.setPrivacySensitive(false)
        val r = builder.build()
        check(r.state == AudioRecord.STATE_INITIALIZED) { "mic AudioRecord not initialized" }
        // Beta10 proven path: pin BEFORE startRecording (live reroute was ignored, beta11).
        if (pinBuiltin) runCatching {
            val am = context.getSystemService(AudioManager::class.java)
            val builtin = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC }
            if (builtin != null) { r.setPreferredDevice(builtin); note("mic pinned builtin pre-start") }
            else note("builtin mic not found; pin skipped")
        }
        return r
    }

    private var voiceCommunication = false

    /** Loopback of call, game and media playback that keeps playing on the device (Android 13+). */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun callRecord(context: Context, rate: Int): AudioRecord {
        check(Build.VERSION.SDK_INT >= 33) { "needs Android 13+" }
        return try { buildPolicyRecord(context, rate, Build.VERSION.SDK_INT >= 34) }
        catch (t: Throwable) {
            note("voice-communication loopback failed: ${describe(t)}; retrying without call audio")
            unregisterPolicy()
            buildPolicyRecord(context, rate, false)
        }
    }

    /**
     * Split loopback (Android 14+): ONE AudioPolicy with TWO loopback-render mixes, call-only
     * (USAGE_VOICE_COMMUNICATION, voiceCommunicationCaptureAllowed) and game/media
     * (MEDIA/GAME/UNKNOWN). The usages are disjoint, so no player is routed to both mixes.
     * Returns (call, game) records, both initialized. On any failure both sinks are released
     * and the policy is unregistered before rethrowing, so the caller can safely register the
     * combined policy instead. Caller still owns startRecording failure cleanup.
     */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun splitRecords(context: Context, rate: Int): Pair<AudioRecord, AudioRecord> {
        check(Build.VERSION.SDK_INT >= 34) { "split needs Android 14+" }
        val callMix = audioMix(mixingRule(listOf(AudioAttributes.USAGE_VOICE_COMMUNICATION), true), rate)
        val gameMix = audioMix(mixingRule(listOf(AudioAttributes.USAGE_MEDIA,
            AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN), false), rate)
        val p = registerPolicy(context, listOf(callMix, gameMix))
        var callSink: AudioRecord? = null
        var gameSink: AudioRecord? = null
        try {
            callSink = sinkFor(context, p, callMix, rate)
            gameSink = sinkFor(context, p, gameMix, rate)
            return callSink to gameSink
        } catch (t: Throwable) {
            runCatching { callSink?.release() }
            runCatching { gameSink?.release() }
            unregisterPolicy()
            throw t
        }
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun buildPolicyRecord(context: Context, rate: Int, withCalls: Boolean): AudioRecord {
        val usages = mutableListOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN)
        if (withCalls) usages.add(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        val mix = audioMix(mixingRule(usages, withCalls), rate)
        val p = registerPolicy(context, listOf(mix))
        voiceCommunication = withCalls
        return sinkFor(context, p, mix, rate)
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun mixingRule(usages: List<Int>, voiceCommAllowed: Boolean): Any {
        val ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule")
        val ruleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
        val ruleBuilder = ruleBuilderClass.getConstructor().newInstance()
        ruleBuilderClass.getMethod("setTargetMixRole", Int::class.javaPrimitiveType)
            .invoke(ruleBuilder, ruleClass.getField("MIX_ROLE_PLAYERS").getInt(null))
        if (voiceCommAllowed) {
            ruleBuilderClass.getMethod("voiceCommunicationCaptureAllowed", Boolean::class.javaPrimitiveType).invoke(ruleBuilder, true)
        }
        val matchUsage = ruleClass.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null)
        val addRule = ruleBuilderClass.getMethod("addMixRule", Int::class.javaPrimitiveType, Any::class.java)
        usages.forEach { addRule.invoke(ruleBuilder, matchUsage, AudioAttributes.Builder().setUsage(it).build()) }
        return ruleBuilderClass.getMethod("build").invoke(ruleBuilder)
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun audioMix(rule: Any, rate: Int): Any {
        val ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule")
        val mixClass = Class.forName("android.media.audiopolicy.AudioMix")
        val mixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
        val mixBuilder = mixBuilderClass.getConstructor(ruleClass).newInstance(rule)
        mixBuilderClass.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build())
        mixBuilderClass.getMethod("setRouteFlags", Int::class.javaPrimitiveType)
            .invoke(mixBuilder, mixClass.getField("ROUTE_FLAG_LOOP_BACK_RENDER").getInt(null))
        return mixBuilderClass.getMethod("build").invoke(mixBuilder)
    }

    /** Registers one policy holding [mixes]; [policy] is only set after a successful register. */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun registerPolicy(context: Context, mixes: List<Any>): Any {
        val mixClass = Class.forName("android.media.audiopolicy.AudioMix")
        val pClass = Class.forName("android.media.audiopolicy.AudioPolicy")
        val pBuilderClass = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
        val pBuilder = pBuilderClass.getConstructor(Context::class.java).newInstance(context)
        mixes.forEach { pBuilderClass.getMethod("addMix", mixClass).invoke(pBuilder, it) }
        val p = pBuilderClass.getMethod("build").invoke(pBuilder)
        val register = AudioManager::class.java.getDeclaredMethod("registerAudioPolicyStatic", pClass).apply { isAccessible = true }
        val result = register.invoke(null, p) as Int
        check(result == 0) { "registerAudioPolicy returned $result" }
        policy = p; policyClass = pClass
        return p
    }

    /** Initialized sink for one mix, or the REMOTE_SUBMIX record for it; throws if neither works. */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun sinkFor(context: Context, p: Any, mix: Any, rate: Int): AudioRecord {
        val mixClass = Class.forName("android.media.audiopolicy.AudioMix")
        val pClass = Class.forName("android.media.audiopolicy.AudioPolicy")
        val sink = runCatching { pClass.getMethod("createAudioRecordSink", mixClass).invoke(p, mix) as? AudioRecord }.getOrNull()
        if (sink != null && sink.state == AudioRecord.STATE_INITIALIZED) return sink
        runCatching { sink?.release() }
        note("policy sink ${if (sink == null) "null" else "uninitialized"}; building REMOTE_SUBMIX record with shell context")
        return submixRecord(context, mix, mixClass, rate)
    }

    /** Same record AudioPolicy.createAudioRecordSink() makes, but attributed explicitly to the shell. */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi", "MissingPermission")
    private fun submixRecord(context: Context, mix: Any, mixClass: Class<*>, rate: Int): AudioRecord {
        val address = mixClass.getMethod("getRegistration").invoke(mix) as String
        val attrsBuilder = AudioAttributes.Builder()
        AudioAttributes.Builder::class.java.getMethod("setInternalCapturePreset", Int::class.javaPrimitiveType).invoke(attrsBuilder, 8) // REMOTE_SUBMIX
        val addTag = AudioAttributes.Builder::class.java.getDeclaredMethod("addTag", String::class.java).apply { isAccessible = true }
        addTag.invoke(attrsBuilder, "addr=$address")
        addTag.invoke(attrsBuilder, "fixedVolume")
        val attrs = attrsBuilder.build()
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        val builder = AudioRecord.Builder()
        AudioRecord.Builder::class.java.getMethod("setAudioAttributes", AudioAttributes::class.java).invoke(builder, attrs)
        builder.setAudioFormat(format).setBufferSizeInBytes(maxOf(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT) * 4, rate * 2))
        if (Build.VERSION.SDK_INT >= 31) builder.setContext(context)
        val r = builder.build()
        check(r.state == AudioRecord.STATE_INITIALIZED) { "submix AudioRecord not initialized (addr $address)" }
        return r
    }

    private fun unregisterPolicy() {
        val p = policy ?: return
        policy = null
        runCatching {
            AudioManager::class.java.getDeclaredMethod("unregisterAudioPolicyAsyncStatic", policyClass).apply { isAccessible = true }.invoke(null, p)
        }.onFailure { note("unregister policy failed: ${describe(it)}") }
    }
}

/** In-memory PCM buffer the app drains over Binder. Capped at ~60 s per stream to bound memory. */
internal class ByteQueue : OutputStream() {
    private var data = ByteArray(1 shl 16)
    private var start = 0
    private var end = 0
    @Volatile var dropped = 0L
        private set
    @Synchronized fun clear() { start = 0; end = 0; dropped = 0 }
    @Synchronized override fun write(b: Int) { write(byteArrayOf(b.toByte()), 0, 1) }
    @Synchronized override fun write(b: ByteArray, off: Int, len: Int) {
        if (end - start + len > LIMIT) { val drop = end - start + len - LIMIT; start += drop.coerceAtMost(end - start); dropped += drop }
        if (end + len > data.size) {
            val size = end - start
            val next = if (size + len > data.size / 2) ByteArray(maxOf(data.size * 2, size + len)) else data
            System.arraycopy(data, start, next, 0, size)
            data = next; start = 0; end = size
        }
        System.arraycopy(b, off, data, end, len); end += len
    }
    @Synchronized fun drain(max: Int): ByteArray {
        val n = minOf(max, end - start) and 1.inv()
        val out = data.copyOfRange(start, start + n)
        start += n
        if (start == end) { start = 0; end = 0 }
        return out
    }
    companion object { const val LIMIT = 48000 * 2 * 60 }
}

/** Writes one capture to a 16-bit mono PCM stream, padded with silence to stay on the timeline. */
internal class ShellStream(private val name: String, initialRecord: AudioRecord, private val out: OutputStream,
                           private val channels: Int, private val rate: Int,
                           private val guardManager:AudioManager?=null,private val reopenMic:(()->AudioRecord)?=null,
                           private val alternateMic:(()->AudioRecord)?=null,private val guardNote:((String)->Unit)?=null,
                           private val smart:Boolean=false,private val smartShare:Boolean=false) {
    @Volatile private var record:AudioRecord?=initialRecord
    private val guard=MicCoexistenceGuard(allowConcurrent=if(smart)smartShare else true)
    private val smartMode=SmartMicMode()
    @Volatile var communicationActive=false
        private set
    private var activeFactory=reopenMic
    private var inputStartedAt=0L
    private var lastInputRead=0L
    private var unlistedSince=0L
    @Volatile var guardReason="ready"
        private set
    @Volatile var lastSilenced:Boolean?=null
        private set
    @Volatile var protectingCall=false
        private set
    @Volatile var guardYields=0
        private set
    private fun releaseInput(){
        val r=record?:return
        record=null
        inputStartedAt=0L;lastInputRead=0L
        runCatching{r.stop()}
        runCatching{r.release()}
    }
    private fun startInput(){
        val r=record?:checkNotNull(activeFactory).invoke().also{record=it}
        try{r.startRecording();check(r.recordingState==AudioRecord.RECORDSTATE_RECORDING){"$name did not start"};inputStartedAt=SystemClock.elapsedRealtime();lastInputRead=inputStartedAt}
        catch(t:Throwable){releaseInput();throw t}
    }
    private fun allowMicrophone(now:Long):Boolean {
        val manager=guardManager?:return true
        val snapshot=externalMicrophones(manager,setOfNotNull(record?.audioSessionId))
        val ownSilenced=runCatching{record?.activeRecordingConfiguration?.isClientSilenced}.getOrNull()
        lastSilenced=ownSilenced
        communicationActive=smartMode.observe(now,snapshot.activity)
        if(smart&&snapshot.telephony)guard.blockUntilIdle("telephone call has priority")
        val unlisted=smartShare&&snapshot.communication&&snapshot.others?.isEmpty()==true
        if(unlisted){
            if(unlistedSince==0L)unlistedSince=now
            if(inputStartedAt>0L&&now-maxOf(inputStartedAt,unlistedSince)>2500L&&
                (ownSilenced==null||now-lastInputRead>2500L))
                guard.blockUntilIdle("VoIP input status or frames unavailable")
        }else unlistedSince=0L
        if(snapshot.active&&ownSilenced==true){
            if(alternateMic!=null&&activeFactory!==alternateMic&&guard.retrySelfSilenced(now,snapshot.others)){
                activeFactory=alternateMic
                guardNote?.invoke("REK mic silenced; attempting safe alternate source once")
            }else guard.blockUntilIdle("REK mic silenced; protecting game input")
        }
        val allowed=guard.mayCapture(now,snapshot.others,snapshot.inCall,unlisted,
            inputStartedAt>0L&&ownSilenced==false&&now-lastInputRead<=1000L)
        if(smart&&allowed&&!communicationActive&&!snapshot.active&&activeFactory!==reopenMic){
            activeFactory=reopenMic
            releaseInput()
            guardNote?.invoke("Smart Mic: Solo source restored")
        }
        protectingCall=!allowed
        guardYields=guard.yields
        if(guardReason!=guard.reason){
            guardReason=guard.reason
            guardNote?.invoke("guard $guardReason, inCall=${snapshot.inCall}, external=${snapshot.others?.size?:-1}, selfSilenced=$ownSilenced")
        }
        return allowed
    }
    private val running = AtomicBoolean(false)
    @Volatile var muted = false
    @Volatile var lastDb = -120f
        private set
    @Volatile var samples = 0L
        private set
    @Volatile var error: String? = null
        private set
    @Volatile var hadSignal = false
        private set
    var startNs = 0L
        private set
    private var aligner = TimelineAligner(rate)
    @Volatile private var paused = false
    @Volatile private var pausedAt = 0L
    @Volatile private var pausedTotal = 0L
    private var thread: Thread? = null

    fun paddedMs() = aligner.padded * 1000 / rate
    /** Beta14 diagnostic only (no pin): which device type Android routed this record to. */
    fun routedType(): Int = runCatching { record?.routedDevice?.type ?: -1 }.getOrDefault(-1)

    @Synchronized fun setPaused(value: Boolean) {
        if (paused == value) return
        val now = SystemClock.elapsedRealtime()
        if (value) pausedAt = now else pausedTotal += now - pausedAt
        paused = value
    }

    fun start() {
        if(allowMicrophone(SystemClock.elapsedRealtime()))startInput()else releaseInput()
        startNs = SystemClock.elapsedRealtimeNanos()
        val startMs = SystemClock.elapsedRealtime()
        running.set(true)
        thread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val input = ShortArray(rate / 50 * channels)
            val bytes = ByteBuffer.allocate(input.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            val silence = ByteArray(rate / 10 * 2)
            var nextAlign = 0L
            var nextGuard=0L
            var nextRetry=0L
            try {
                while (running.get()) {
                    val clock=SystemClock.elapsedRealtime()
                    if(guardManager!=null&&clock>=nextGuard){
                        nextGuard=clock+80
                        if(!allowMicrophone(clock)){releaseInput();lastDb=-120f}
                        else if(record==null&&clock>=nextRetry){
                            try{startInput()}catch(t:Throwable){
                                error="mic reopen "+t.javaClass.simpleName
                                if(smart&&communicationActive)guard.blockUntilIdle("communication input could not start")
                                nextRetry=clock+1500
                            }
                        }
                    }
                    val n = record?.read(input,0,input.size,AudioRecord.READ_NON_BLOCKING)?:0
                    if(n<0){
                        error="read $n"
                        if(guardManager==null)break
                        releaseInput();lastDb=-120f
                        guard.blockUntilIdle();nextRetry=clock+1500
                    }
                    if (n > 0) {
                        lastInputRead=clock
                        val frames = n / channels
                        bytes.clear()
                        var energy = 0.0
                        for (f in 0 until frames) {
                            var v = 0
                            for (c in 0 until channels) v += input[f * channels + c]
                            val s = if (muted) 0 else v / channels
                            energy += s.toDouble() * s
                            bytes.putShort(s.toShort())
                        }
                        val db = AudioMath.db((kotlin.math.sqrt(energy / frames.coerceAtLeast(1)) / 32768.0).toFloat())
                        lastDb = db
                        if (db > -70f) hadSignal = true
                        if (!paused) { out.write(bytes.array(), 0, frames * 2); aligner.advance(frames.toLong()); samples += frames }
                    } else Thread.sleep(5)
                    val now = SystemClock.elapsedRealtime()
                    if (!paused && now >= nextAlign) {
                        var missing = aligner.pad(now - startMs - pausedTotal)
                        while (missing > 0) {
                            val k = minOf(missing, (silence.size / 2).toLong()).toInt()
                            out.write(silence, 0, k * 2); aligner.advance(k.toLong(), true); missing -= k
                        }
                        nextAlign = now + 100
                    }
                }
            } catch (t: Throwable) { error = t.javaClass.simpleName }
        }, "REK shell $name").also { it.start() }
    }

    fun stop() {
        running.set(false)
        runCatching { thread?.join(2000) }
        releaseInput()
        runCatching { out.flush() }; runCatching { out.close() }
    }
}

/** Minimal app environment for the shell process (after scrcpy's Workarounds/FakeContext). */
internal object ShellEnv {
    const val SHELL_PACKAGE = "com.android.shell"

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi", "SoonBlockedPrivateApi")
    fun prepare(base: Context?, note: (String) -> Unit): Context {
        val atClass = Class.forName("android.app.ActivityThread")
        var thread = runCatching { atClass.getMethod("currentActivityThread").invoke(null) }.getOrNull()
        if (thread == null) {
            thread = runCatching {
                val t = atClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
                atClass.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.set(null, t)
                atClass.getDeclaredField("mSystemThread").apply { isAccessible = true }.setBoolean(t, true)
                t
            }.onFailure { note("ActivityThread: ${it.javaClass.simpleName}") }.getOrNull()
        }
        val system = base ?: runCatching { atClass.getDeclaredMethod("getSystemContext").invoke(thread) as Context }
            .onFailure { note("system context: ${it.javaClass.simpleName}") }.getOrThrow()
        val context = ShellContext(system)
        if (thread != null) {
            runCatching {
                val bindClass = Class.forName("android.app.ActivityThread\$AppBindData")
                val bind = bindClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
                bindClass.getDeclaredField("appInfo").apply { isAccessible = true }.set(bind, ApplicationInfo().apply { packageName = SHELL_PACKAGE })
                // Always set (like scrcpy): AudioPolicy.createAudioRecordSink() builds its AudioRecord
                // without a Context, so attribution comes from ActivityThread. Beta 12 only filled it
                // when empty and the sink came out uninitialized under REK's package name.
                atClass.getDeclaredField("mBoundApplication").apply { isAccessible = true }.set(thread, bind)
            }.onFailure { note("app info: ${it.javaClass.simpleName}") }
            runCatching {
                val app = android.app.Instrumentation.newApplication(android.app.Application::class.java, context)
                atClass.getDeclaredField("mInitialApplication").apply { isAccessible = true }.set(thread, app)
            }.onFailure { note("app context: ${it.javaClass.simpleName}") }
        }
        return context
    }
}

/** Context that identifies as the shell package so permission and app-op checks match uid 2000. */
@SuppressLint("NewApi")
internal class ShellContext(base: Context) : ContextWrapper(base) {
    override fun getPackageName(): String = ShellEnv.SHELL_PACKAGE
    override fun getOpPackageName(): String = ShellEnv.SHELL_PACKAGE
    override fun getAttributionSource(): AttributionSource =
        AttributionSource.Builder(Process.myUid()).setPackageName(ShellEnv.SHELL_PACKAGE).build()
    override fun getApplicationContext(): Context = this
    override fun createPackageContext(packageName: String, flags: Int): Context = this
}
