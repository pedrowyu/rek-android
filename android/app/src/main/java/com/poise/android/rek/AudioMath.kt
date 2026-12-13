package com.poise.android.rek

import kotlin.math.*

object AudioMath {
    fun db(ratio: Float): Float = if (ratio > 0f) (20 * log10(ratio.toDouble())).toFloat().coerceAtLeast(-120f) else -120f
    fun linear(db: Float): Float = 10.0.pow(db / 20.0).toFloat()
    fun rms(x: FloatArray): Float = sqrt(x.fold(0.0) { sum, v -> sum + v.toDouble() * v } / x.size.coerceAtLeast(1)).toFloat()
    fun peak(x: FloatArray): Float = x.maxOfOrNull { abs(it) } ?: 0f
}

/**
 * Recording-only microphone gain: optional AGC, makeup gain ramped across each frame and a
 * per-sample peak limiter (instant attack, smooth release). Beta 04 scaled whole 10 ms frames,
 * which produced audible gain steps ("pumping") at high gain; this version changes gain smoothly
 * and still guarantees no output sample exceeds [ceiling].
 */
class MicGain(@Volatile var maxDb: Float, private val automatic: Boolean,
              sampleRate: Int = 48000, private val ceiling: Float = 0.95f, releaseMs: Float = 80f) {
    private var agcDb = 0f
    private var lastMakeup = Float.NaN
    private var limiter = 1f
    private val release = 1f - exp(-1f / (releaseMs / 1000f * sampleRate.coerceAtLeast(1000)))

    fun process(samples: FloatArray): FloatArray {
        if (samples.isEmpty()) return samples
        val level = AudioMath.db(AudioMath.rms(samples))
        val cap = maxDb.coerceIn(0f, 30f)
        val target = if (!automatic) cap else if (level < -60f) 0f else (-20f - level).coerceIn(0f, cap)
        agcDb = if (automatic) agcDb + (target - agcDb) * (if (target < agcDb) 0.25f else 0.025f) else target
        val makeup = AudioMath.linear(agcDb)
        val start = if (lastMakeup.isNaN()) makeup else lastMakeup
        lastMakeup = makeup
        val n = samples.size
        return FloatArray(n) { i ->
            val g = start + (makeup - start) * (i + 1) / n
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
    val SAFE = listOf("MIC", "VOICE_RECOGNITION", "UNPROCESSED")
    fun chain(preferred: String, unprocessedSupported: Boolean): List<String> =
        (listOf(preferred) + SAFE).distinct().filter { it in SAFE && (it != "UNPROCESSED" || unprocessedSupported) }
            .ifEmpty { listOf("MIC") }
}

/** Decides when to reopen the microphone and with which source. Pure logic for unit tests. */
class MicRecovery(private val chain: List<String>, private val maxRestarts: Int = 8,
                  private val silencedLimitMs: Long = 3000) {
    var index = 0
        private set
    var restarts = 0
        private set
    private var failuresOnSource = 0
    private var silencedSince = -1L
    private var rotationDone = false
    val source get() = chain[index]
    val log = mutableListOf<String>()

    /** A read error or missing frames. Retries the same source once, then rotates. */
    fun onFailure(reason: String): String? {
        if (restarts >= maxRestarts) { log.add("$source: $reason; giving up"); return null }
        restarts++; failuresOnSource++
        if (failuresOnSource >= 2 && chain.size > 1) { index = (index + 1) % chain.size; failuresOnSource = 0 }
        log.add("restart #$restarts -> $source ($reason)")
        return source
    }

    /** Reports silencing state; returns a new source when a rotation should be tried. */
    fun onSilenced(silenced: Boolean, nowMs: Long, inCall: Boolean): String? {
        if (!silenced) { silencedSince = -1; return null }
        if (silencedSince < 0) silencedSince = nowMs
        if (!inCall || rotationDone || chain.size < 2 || restarts >= maxRestarts) return null
        if (nowMs - silencedSince < silencedLimitMs) return null
        silencedSince = nowMs
        log.add("$source silenced by Android")
        index++; restarts++; failuresOnSource = 0
        if (index >= chain.size - 1) rotationDone = true
        index = index.coerceAtMost(chain.size - 1)
        log.add("restart #$restarts -> $source (silenced)")
        return source
    }

    fun backoffMs() = (250L shl restarts.coerceAtMost(4)).coerceAtMost(4000L)
}
