package com.poise.android.rek

import kotlin.math.*

object AudioMath {
    fun db(ratio: Float): Float = if (ratio > 0f) (20 * log10(ratio.toDouble())).toFloat().coerceAtLeast(-120f) else -120f
    fun linear(db: Float): Float = 10.0.pow(db / 20.0).toFloat()
    fun rms(x: FloatArray): Float = sqrt(x.fold(0.0) { sum, v -> sum + v.toDouble() * v } / x.size.coerceAtLeast(1)).toFloat()
    fun peak(x: FloatArray): Float = x.maxOfOrNull { abs(it) } ?: 0f
}

/**
 * Silence gate decision for the live denoiser path, fed the RAW frame (before the model)
 * so speech opens it before the denoised output emerges 16-32 ms later. Hysteresis
 * (-50 open / -56 close dBFS RMS) plus 350 ms hang: pauses close, word gaps do not.
 * Starts open so the first words are never cut. Pure and unit-tested.
 */
class SilenceGate(sampleRate: Int) {
    var open = true
        private set
    /** True when the current raw frame counts as speech (AGC may adapt on it). */
    var speech = false
        private set
    private val hangSamples = sampleRate.coerceAtLeast(1000) * 350 / 1000
    private var hangLeft = hangSamples
    /** Adaptive room-noise floor (dBFS): hiss/reverb tail above the fixed threshold
     *  used to keep the gate open; now the open threshold rides 9 dB above the floor,
     *  clamped so quiet speech still opens it. */
    var noiseFloorDb = -62f
        private set
    fun update(raw: FloatArray): SilenceGate {
        val level = AudioMath.db(AudioMath.rms(raw))
        if (level < noiseFloorDb + 3f) noiseFloorDb += (level - noiseFloorDb) * 0.02f
        else noiseFloorDb += 0.0002f // very slow rise; beta2 rose 0.2 dB/s and gated quiet speech out
        noiseFloorDb = noiseFloorDb.coerceIn(-75f, -45f)
        val openDb = -50f // fixed beta1 threshold; adaptive gate hurt denoise perception
        val closeDb = openDb - 6f
        when {
            level >= openDb -> { open = true; hangLeft = hangSamples; speech = true }
            open && level >= closeDb -> { hangLeft = hangSamples; speech = true }
            else -> {
                speech = false
                if (open) { hangLeft -= raw.size; if (hangLeft <= 0) open = false }
            }
        }
        return this
    }
}

/**
 * Recording-only microphone gain: optional AGC, makeup gain ramped across each frame and a
 * per-sample peak limiter (instant attack, smooth release). Beta 04 scaled whole 10 ms frames,
 * which produced audible gain steps ("pumping") at high gain; this version changes gain smoothly
 * and still guarantees no output sample exceeds [ceiling].
 *
 * With [silenceGate] (live DeepFilter/GTCRN path) a hysteresis gate runs after the denoiser and
 * before the makeup gain: Pedro heard a harsh residual whenever he went quiet solo, because the
 * denoiser output was never gated and the AGC kept lifting what was left. The gate holds open
 * 350 ms after speech, then fades the pause down 20 dB (not to digital zero), and the AGC is
 * frozen while the gate is closed so it cannot chase the residual back up.
 */
class MicGain(@Volatile var maxDb: Float, private val automatic: Boolean,
              sampleRate: Int = 48000, private val ceiling: Float = 0.95f, releaseMs: Float = 80f,
              gateFloorDb: Float = -24f) {
    private var agcDb = 0f
    private var lastMakeup = Float.NaN
    private var limiter = 1f
    private val release = 1f - exp(-1f / (releaseMs / 1000f * sampleRate.coerceAtLeast(1000)))
    // Silence gate state (see class doc). Thresholds are on the denoised frame RMS.
    private val gateFloor = AudioMath.linear(gateFloorDb) // beta5: -24 dB (was -20, hiss audible)
    private var gateGain = 1f
    private val gateAttack = 1f - exp(-1f / (0.003f * sampleRate.coerceAtLeast(1000)))
    private val gateRelease = 1f - exp(-1f / (0.070f * sampleRate.coerceAtLeast(1000)))
    /** Current gate gain (1 = open, ~0.1 = closed). For tests/UI. */
    val currentGateGain: Float get() = gateGain
    /** AGC gain currently applied, in dB. For tests. */
    val currentAgcDb: Float get() = agcDb

    fun process(samples: FloatArray, gate: SilenceGate? = null): FloatArray {
        if (samples.isEmpty()) return samples
        val level = AudioMath.db(AudioMath.rms(samples))
        val cap = maxDb.coerceIn(0f, 30f)
        val gateTarget = if (gate == null || gate.open) 1f else gateFloor
        // AGC adapts only on speech frames; on residual noise it stays frozen.
        val gateClosed = gate != null && !gate.speech
        // AGC target -16 dBFS (Beta 12; was -20) so the user's voice sits closer to Discord's levelled voices.
        // Frozen while the silence gate is closed: adapting on residual noise is what lifted it.
        if (!gateClosed) {
            val target = if (!automatic) cap else if (level < -60f) 0f else (-16f - level).coerceIn(0f, cap)
            agcDb = if (automatic) agcDb + (target - agcDb) * (if (target < agcDb) 0.25f else 0.025f) else target
        } else if (!automatic) {
            agcDb = cap
        }
        val makeup = AudioMath.linear(agcDb)
        val start = if (lastMakeup.isNaN()) makeup else lastMakeup
        lastMakeup = makeup
        val n = samples.size
        return FloatArray(n) { i ->
            if (gate != null) {
                val coeff = if (gateTarget > gateGain) gateAttack else gateRelease
                gateGain += (gateTarget - gateGain) * coeff
            }
            val g = (start + (makeup - start) * (i + 1) / n) * if (gate != null) gateGain else 1f
            val x = samples[i] * g
            val a = abs(x)
            val needed = if (a > ceiling) ceiling / a else 1f
            limiter = if (needed < limiter) needed else limiter + (needed - limiter) * release
            (x * limiter).coerceIn(-ceiling, ceiling)
        }
    }
}

/**
 * Keeps a captured PCM track on the recording timeline. When the source stalls, is restarted or
 * Android stops delivering frames, the writer falls behind wall-clock time; [pad] returns how
 * many zero samples to insert so later audio stays in sync with the video. A cushion is left
 * so normal buffering latency never causes the track to run ahead.
 */
class TimelineAligner(private val rate: Int, triggerMs: Long = 300, cushionMs: Long = 100) {
    private val trigger = triggerMs * rate / 1000
    private val cushion = cushionMs * rate / 1000
    var written = 0L
        private set
    var padded = 0L
        private set
    fun expected(activeMs: Long) = activeMs.coerceAtLeast(0) * rate / 1000
    fun pad(activeMs: Long): Long {
        val deficit = expected(activeMs) - written
        return if (deficit > trigger) deficit - cushion else 0L
    }
    fun advance(samples: Long, isPadding: Boolean = false) {
        written += samples
        if (isPadding) padded += samples
    }
}

/**
 * Safe microphone sources for recording next to a call. VOICE_COMMUNICATION and CAMCORDER are
 * excluded on purpose: they are privacy-sensitive on Android 10+ and could take the microphone
 * away from Discord/WhatsApp, which would change what friends hear.
 */
object MicSources {
    val SAFE = listOf("MIC", "VOICE_RECOGNITION", "UNPROCESSED", "DEFAULT")
    /** Beta14 A/B only: chosen explicitly by the user, used for the whole recording
     *  (never switched mid-call). CAMCORDER often keeps the camera mic tuning;
     *  VOICE_COMMUNICATION is the call tuning itself. Neither is ever auto-rotated to. */
    val TEST = listOf("CAMCORDER", "VOICE_COMMUNICATION")
    val ALL = SAFE + TEST
    fun chain(preferred: String, unprocessedSupported: Boolean): List<String> =
        (listOf(preferred) + SAFE).distinct().filter { (it in ALL) && (it != "UNPROCESSED" || unprocessedSupported) }
            .ifEmpty { listOf("MIC") }
    /**
     * During a call AOSP's audio policy (AudioPolicyService::updateUidStates_l) lets an accessibility
     * service capture next to a privacy-sensitive call only when it is "on top" and the source is
     * VOICE_RECOGNITION (or HOTWORD, which apps cannot use). Beta 06 on the Galaxy A54 recorded
     * silence with MIC for the whole Discord call, so calls always start with VOICE_RECOGNITION.
     */
    /**
     * Beta 08 on the A54 (built-in mic, Discord call): DEFAULT delivered frames but 0% audio;
     * VOICE_RECOGNITION delivered real audio. Glip (RootEncoder issue #2067) uses VOICE_RECOGNITION
     * with headsets and DEFAULT without. [first] is the source that last worked in a call on this phone.
     */
    fun callChain(unprocessedSupported: Boolean, first: String? = null): List<String> =
        (listOfNotNull(first?.takeIf { it in SAFE }) + listOf("VOICE_RECOGNITION", "DEFAULT", "MIC") +
            if (unprocessedSupported) listOf("UNPROCESSED") else emptyList()).distinct()
}

/**
 * Decides when to reopen the microphone and with which source. Pure logic for unit tests.
 * Two chains: the user's choice outside calls and [callChain] during calls. While audio stays
 * dead in a call it keeps rotating, waiting 3 s, 6 s, 12 s, then 20 s between attempts.
 */
class MicRecovery(private val userChain: List<String>, private val maxRestarts: Int = 40,
                  private val silencedLimitMs: Long = 3000, private val callChain: List<String> = userChain) {
    private var chain = userChain
    var index = 0
        private set
    var restarts = 0
        private set
    private var failuresOnSource = 0
    private var silencedSince = -1L
    private var rotations = 0
    /** Source that delivered live audio during the current call; REK returns to it and waits longer. */
    var proven: String? = null
        private set
    val source get() = chain[index]
    val log = mutableListOf<String>()

    /** Switches between the user chain and the call chain; true when the source changed. */
    fun setCall(inCall: Boolean): Boolean {
        val target = if (inCall) callChain else userChain
        if (target == chain) return false
        val before = source
        chain = target; index = 0; rotations = 0; silencedSince = -1; failuresOnSource = 0
        log.add((if (inCall) "call started" else "call ended") + ": source $before -> $source")
        return before != source
    }

    /** A read error or missing frames. Retries the same source once, then rotates. */
    fun onFailure(reason: String): String? {
        if (restarts >= maxRestarts) { log.add("$source: $reason; giving up"); return null }
        restarts++; failuresOnSource++
        if (failuresOnSource >= 2 && chain.size > 1) { index = (index + 1) % chain.size; failuresOnSource = 0 }
        log.add("restart #$restarts -> $source ($reason)")
        return source
    }

    /** Reports whether the recorded audio is dead; returns a new source when one should be tried. */
    fun onSilenced(silenced: Boolean, nowMs: Long, inCall: Boolean): String? {
        if (!silenced) {
            silencedSince = -1; rotations = 0
            if (inCall && proven != source) { proven = source; log.add("$source delivers audio in call") }
            return null
        }
        if (silencedSince < 0) silencedSince = nowMs
        if (!inCall || chain.size < 2 || restarts >= maxRestarts) return null
        val base = if (source == proven) silencedLimitMs * 3 else silencedLimitMs
        val limit = (base shl rotations.coerceAtMost(3)).coerceAtMost(20_000L)
        if (nowMs - silencedSince < limit) return null
        silencedSince = nowMs
        log.add("$source dead for ${limit / 1000} s")
        val back = proven?.let { chain.indexOf(it) } ?: -1
        index = if (back >= 0 && back != index) back else (index + 1) % chain.size
        restarts++; rotations++; failuresOnSource = 0
        log.add("restart #$restarts -> $source (silenced)")
        return source
    }

    fun backoffMs() = (250L shl restarts.coerceAtMost(4)).coerceAtMost(4000L)
}
