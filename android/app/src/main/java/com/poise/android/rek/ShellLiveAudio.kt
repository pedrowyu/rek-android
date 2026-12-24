package com.poise.android.rek

import android.os.SystemClock
import com.pedro.encoder.Frame
import com.pedro.encoder.input.audio.GetMicrophoneData
import com.pedro.library.util.sources.audio.AudioSource
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.CountDownLatch
import kotlin.math.abs
import kotlin.math.roundToInt

/** The shell service already emits 16-bit mono PCM for each real capture stream. */
internal data class ShellLiveLayout(val voice: Boolean, val internal: Boolean, val split: Boolean) {
    companion object {
        fun parse(result: String, wantVoice: Boolean, wantInternal: Boolean): ShellLiveLayout? {
            val fields = result.split(';').mapNotNull {
                val i = it.indexOf('=')
                if (i <= 0) null else it.substring(0, i) to it.substring(i + 1)
            }.toMap()
            fun started(key: String) = (fields[key]?.toLongOrNull() ?: 0L) > 0
            val voice = started("micStartNs")
            val internal = started("callStartNs")
            val split = fields["split"] == "1" && internal && started("gameStartNs")
            if (fields["ok"] != "1" || wantVoice && !voice ||
                wantInternal && (!internal || fields["voiceComm"] != "true")) return null
            // No third channel unless both loopbacks really started.
            return ShellLiveLayout(wantVoice && voice, wantInternal && internal, wantInternal && split)
        }
    }
}

/** Mono voice, game and optionally independent call. One stereo AAC master. */
internal data class ShellMixLevels(val voice: Float?, val game: Float?, val call: Float?,
    val master: Float?, val clipped: Boolean)

internal object ShellLiveMix {
    private fun gain(value: Float, muted: Boolean) = if (muted) 0f else
        value.takeIf { it.isFinite() }?.coerceIn(0f, 1.5f) ?: 1f
    private fun db(peak: Float) = if (peak > 0f) AudioMath.db(peak) else null
    fun mix(out: ByteArray, voice: FloatArray?, game: FloatArray?, call: FloatArray?,
        voiceGain: Float, voiceMute: Boolean, gameGain: Float, gameMute: Boolean,
        callGain: Float, callMute: Boolean, masterGain: Float, masterMute: Boolean, media: FloatArray? = null, mediaStereo: Boolean = false): ShellMixLevels {
        val vg = gain(voiceGain, voiceMute)
        val gg = gain(gameGain, gameMute)
        val cg = gain(callGain, callMute)
        val mg = gain(masterGain, masterMute)
        var vp = 0f; var gp = 0f; var cp = 0f; var mp = 0f; var clip = false
        fun sample(track: FloatArray?, index: Int) = (track?.getOrNull(index) ?: 0f).let { if (it.isFinite()) it else 0f }
        for (i in 0 until out.size / 4) {
            val v = sample(voice, i) * vg
            val g = sample(game, i) * gg
            val c = sample(call, i) * cg
            vp = maxOf(vp, abs(v)); gp = maxOf(gp, abs(g)); cp = maxOf(cp, abs(c))
            for (channel in 0..1) {
                val mixed = (v + g + c + sample(media,if(mediaStereo)i*2+channel else i)) * mg
                clip = clip || abs(mixed) >= 1f
                mp = maxOf(mp, abs(mixed).coerceAtMost(1f))
                val pcm = (mixed.coerceIn(-1f, 32767f / 32768f) * 32768f).roundToInt()
                val pos = i * 4 + channel * 2
                out[pos] = pcm.toByte(); out[pos + 1] = (pcm shr 8).toByte()
            }
        }
        return ShellMixLevels(if (voice != null) db(vp) else null, if (game != null) db(gp) else null,
            if (call != null) db(cp) else null, db(mp), clip)
    }
}

/** RootEncoder custom PCM source. No app AudioRecord or playback loopback is opened
 * alongside the shell capture. Binder and DSP stay off the service/UI thread. */
internal class ShellLiveAudio(private val shell: IRekShell, val layout: ShellLiveLayout,
    private val processor: LiveVoiceProcessor?, private val settings: () -> LiveStatus,
    private val onLevels: (ShellMixLevels) -> Unit, private val onFailure: () -> Unit,
    private val onTracks: (FloatArray?,FloatArray?,FloatArray?,LiveStatus) -> Unit = { _,_,_,_ -> },
    private val media: (Int) -> FloatArray? = { null }, private val mediaStereo: Boolean = false) : AudioSource() {
    private val running = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val released = CountDownLatch(1)
    private var worker: Thread? = null
    private var maxInput = 1920
    private val voiceRing = LiveVoiceRing()
    private val gameRing = LiveVoiceRing()
    private val callRing = LiveVoiceRing()
    private var pendingVoice = FloatArray(0)
    private var pendingSize = 0

    override fun create(sampleRate: Int, isStereo: Boolean, echoCanceler: Boolean, noiseSuppressor: Boolean) =
        sampleRate == 48000 && isStereo && !closed.get()

    override fun getMaxInputSize() = maxInput
    override fun setMaxInputSize(size: Int) { maxInput = size.coerceAtLeast(1920) }
    override fun isRunning() = running.get()

    private fun drain(stream: Int): FloatArray {
        // Drain a bounded chunk, retaining only the newest 200 ms locally.
        val bytes = shell.read(stream, 65536)
        val count = bytes.size / 2
        val first = (count - 9600).coerceAtLeast(0)
        return FloatArray(count - first) { LiveAudioMix.pcmAt(bytes, (it + first) * 2) }
    }

    private fun feedVoice(data: FloatArray) {
        val p = processor ?: return
        if (pendingVoice.size != p.directSamples) pendingVoice = FloatArray(p.directSamples)
        for (sample in data) {
            pendingVoice[pendingSize++] = sample
            if (pendingSize == pendingVoice.size) {
                // The shell tracks share a 48-kHz clock. The voice model may require 16 kHz.
                val factor = p.directSamples / p.frameSize
                val frame = FloatArray(p.frameSize) { i ->
                    var sum = 0f
                    repeat(factor) { j -> sum += pendingVoice[i * factor + j] }
                    sum / factor
                }
                voiceRing.offer(p.process(frame))
                pendingSize = 0
            }
        }
    }

    override fun start(getMicrophoneData: GetMicrophoneData) {
        if (closed.get() || !running.compareAndSet(false, true)) return
        worker = Thread({
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
                // Initial backlog was captured during preparation, not part of the live timeline.
                if (layout.voice) shell.read(0, 65536)
                if (layout.internal) shell.read(1, 65536)
                if (layout.split) shell.read(2, 65536)
                var next = SystemClock.elapsedRealtimeNanos()
                var lastMeter = 0L
                while (running.get()) {
                    if (layout.voice) feedVoice(drain(0))
                    if (layout.internal) {
                        if (layout.split) { callRing.offer(drain(1)); gameRing.offer(drain(2)) }
                        else gameRing.offer(drain(1))
                    }
                    val cfg = settings()
                    val out = ByteArray(1920)
                    val voice = if (layout.voice) voiceRing.take(480) else null
                    val game = if (layout.internal) gameRing.take(480) else null
                    val call = if (layout.split) callRing.take(480) else null
                    onTracks(voice,game,call,cfg)
                    val levels = ShellLiveMix.mix(out,voice,game,call,
                        cfg.voiceGain, cfg.voiceMuted, cfg.gameGain, cfg.gameMuted, cfg.callGain, cfg.callMuted,
                        cfg.gain, cfg.muted, media(480),mediaStereo)
                    if (!running.get()) break
                    // 10 ms of real PCM per frame. Never send a burst to catch up after a stall.
                    getMicrophoneData.inputPCMData(Frame(out, 0, out.size, System.nanoTime() / 1000))
                    val now = SystemClock.elapsedRealtimeNanos()
                    if (now - lastMeter >= 100_000_000L) { lastMeter = now; onLevels(levels) }
                    next += 10_000_000L
                    if (next < now - 20_000_000L) next = now + 10_000_000L
                    val remaining = next - now
                    if (remaining > 0) Thread.sleep(remaining / 1_000_000L, (remaining % 1_000_000L).toInt())
                }
            } catch (_: InterruptedException) {
                // Normal stop.
            } catch (_: Exception) {
                if (running.get()) onFailure()
            } catch (_: LinkageError) {
                if (running.get()) onFailure()
            } finally {
                running.set(false)
                closeResources()
            }
        }, "REK live Shizuku PCM").also { it.start() }
    }

    override fun stop() {
        running.set(false)
        worker?.interrupt()
        // Do not block the main thread on Binder or close a model during native inference.
        if (worker == null) Thread({ closeResources() }, "REK shell release").start()
    }

    override fun release() = stop()

    // Called off main; no new recorder may acquire the shared shell until teardown ends.
    fun awaitReleased() { released.await() }

    private fun closeResources() {
        if (!closed.compareAndSet(false, true)) return
        try {
            runCatching { shell.stop() }
            runCatching { processor?.close() }
            voiceRing.clear(); gameRing.clear(); callRing.clear()
        } finally { released.countDown() }
    }
}
