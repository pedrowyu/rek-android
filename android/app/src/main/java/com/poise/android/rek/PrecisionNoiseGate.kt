package com.poise.android.rek

import kotlin.math.*

/**
 * Beta6 precision noise gate (Pedro: "noise gate com mais precisão").
 *
 * The old gate was broadband-only with a fixed -50 dBFS threshold: room hiss above
 * that kept it open and the AGC lifted the residue in every pause. This gate is
 * two layers, both calibrated from the actual room instead of a fixed number:
 *
 * 1. Spectral expander (per-frequency): STFT, per-bin noise PSD estimated by
 *    minimum statistics over a ~1.3 s sliding window (the quietest recent level
 *    of each bin = the room), Wiener-style gain per bin. Hiss lives in bins where
 *    speech is absent, so it is pushed down even while Pedro talks; voice bins
 *    (SNR high) pass untouched, which is what keeps it from sounding robotic.
 *    Above 6 kHz (where his chiado concentrates) suppression is stronger when
 *    no speech is present.
 * 2. Broadband expander: adaptive threshold riding [marginDb] above the tracked
 *    room floor; below it, gain falls smoothly (expander slope, not a hard mute)
 *    to the intensity floor after a 250 ms hang, so word endings are not cut.
 *
 * Speech presence comes from the voice band (300-3400 Hz) bin SNRs, not raw
 * level, so loud hiss alone does not open the gate. While speech is present the
 * per-bin floor is raised (max -16 dB) so consonants are never eaten.
 *
 * Streaming: any frame size in, same size out, one hop (~11 ms) of delay.
 * Pure Kotlin, no Android deps, unit-tested.
 */
enum class GateIntensity(val floorDb: Float, val alpha: Float, val marginDb: Float, val expanderFloorDb: Float) {
    OFF(0f, 0f, 0f, 0f),
    LIGHT(-24f, 1.0f, 7f, -10f),
    STANDARD(-32f, 1.5f, 9f, -16f),
    STRONG(-42f, 2.5f, 11f, -22f);

    companion object {
        fun from(name: String?): GateIntensity = entries.firstOrNull { it.name == name } ?: STANDARD
    }
}

class PrecisionNoiseGate(
    private val sampleRate: Int,
    @Volatile var intensity: GateIntensity = GateIntensity.STANDARD,
) {
    private val fftSize = if (sampleRate >= 32000) 1024 else 512
    private val hop = fftSize / 2
    private val bins = fftSize / 2 + 1
    private val window = FloatArray(fftSize) { (0.5 - 0.5 * cos(2.0 * PI * it / fftSize)).toFloat() }

    // Input accumulation / output queue (OLA)
    private val inBuf = FloatArray(fftSize)
    private var inFill = 0
    private val ola = FloatArray(fftSize)
    private val olaNorm = FloatArray(fftSize)
    private val outQueue = ArrayDeque<Float>()

    // Per-bin noise tracking: ring of smoothed PSD frames for minimum statistics
    private val histHops = (sampleRate * 13 / 10 / hop).coerceIn(40, 200) // ~1.3 s
    private val hist = Array(histHops) { FloatArray(bins) }
    private var histPos = 0
    private var histCount = 0
    private val smoothPsd = FloatArray(bins) { -1f }
    private val gainPrev = FloatArray(bins) { 1f }
    private val re = FloatArray(fftSize)
    private val im = FloatArray(fftSize)

    // Broadband expander state
    private var roomFloorDb = -62f
    private var expanderGain = 1f
    private var hangLeft = 0
    private val hangHops = (sampleRate / 4 / hop).coerceAtLeast(1) // 250 ms

    /** Diagnostics for the UI/log: tracked room floor and last speech decision. */
    var noiseFloorDb = -62f
        private set
    var speechPresent = false
        private set
    var lastGainDb = 0f
        private set

    fun process(input: FloatArray): FloatArray {
        if (intensity == GateIntensity.OFF) return input
        for (x in input) {
            inBuf[inFill++] = x
            if (inFill == fftSize) {
                processHop()
                // shift by hop
                inBuf.copyInto(inBuf, 0, hop, fftSize)
                inFill = fftSize - hop
            }
        }
        val out = FloatArray(input.size)
        for (i in out.indices) out[i] = if (outQueue.isEmpty()) 0f else outQueue.removeFirst()
        return out
    }

    private fun processHop() {
        val cfg = intensity
        for (i in 0 until fftSize) { re[i] = inBuf[i] * window[i]; im[i] = 0f }
        fft(re, im, false)
        val psd = FloatArray(bins)
        for (b in 0 until bins) psd[b] = re[b] * re[b] + im[b] * im[b]
        // Smoothed PSD into the min-statistics ring
        for (b in 0 until bins) {
            smoothPsd[b] = if (smoothPsd[b] < 0f) psd[b] else 0.7f * smoothPsd[b] + 0.3f * psd[b]
            hist[histPos][b] = smoothPsd[b]
        }
        histPos = (histPos + 1) % histHops
        if (histCount < histHops) histCount++

        // Voice-band speech presence from bin SNRs against the room estimate
        val binHz = sampleRate.toFloat() / fftSize
        val vbLo = (300 / binHz).toInt().coerceIn(1, bins - 1)
        val vbHi = (3400 / binHz).toInt().coerceIn(vbLo + 1, bins)
        var speechBins = 0
        val ratios = FloatArray(bins)
        for (b in 0 until bins) {
            var mn = Float.MAX_VALUE
            for (h in 0 until histCount) if (hist[h][b] < mn) mn = hist[h][b]
            val noise = mn * 2f + 1e-12f // min-statistics bias compensation
            ratios[b] = psd[b] / noise
            if (b in vbLo until vbHi && ratios[b] > 6f) speechBins++
        }
        val speech = speechBins > (vbHi - vbLo) * 0.22f
        speechPresent = speech
        if (speech) hangLeft = hangHops else if (hangLeft > 0) hangLeft--
        val inSpeech = speech || hangLeft > 0

        // Broadband room floor from hop RMS (min-tracking, slow rise)
        var e = 0.0
        for (i in 0 until hop) { val v = inBuf[i].toDouble(); e += v * v }
        val levelDb = AudioMath.db(sqrt(e / hop).toFloat())
        if (!speech) {
            roomFloorDb = if (levelDb < roomFloorDb) roomFloorDb + (levelDb - roomFloorDb) * 0.15f
                          else roomFloorDb + (levelDb - roomFloorDb) * 0.01f
            roomFloorDb = roomFloorDb.coerceIn(-80f, -35f)
        }
        noiseFloorDb = roomFloorDb

        // Broadband expander target: smooth slope below threshold, floor at bottom
        val threshold = roomFloorDb + cfg.marginDb
        val expTargetDb = when {
            inSpeech || levelDb >= threshold -> 0f
            else -> max(cfg.expanderFloorDb, (levelDb - threshold) * 1.5f)
        }
        val expTarget = AudioMath.linear(expTargetDb)
        val expCoeff = if (expTarget > expanderGain) 0.6f else 0.18f
        expanderGain += (expTarget - expanderGain) * expCoeff

        // Per-bin spectral gain
        val floor = AudioMath.linear(cfg.floorDb)
        val speechFloor = max(floor, AudioMath.linear(-16f))
        val gains = FloatArray(bins)
        var gainSum = 0.0
        for (b in 0 until bins) {
            val snr = max(ratios[b] - 1f, 0f)
            var g = snr / (snr + cfg.alpha)
            if (!inSpeech && b * binHz > 6000f) g *= 0.4f // chiado band
            g = max(g, if (inSpeech) speechFloor else floor)
            gains[b] = g
        }
        // Frequency smoothing (avoid musical noise), then temporal attack/release
        for (b in 0 until bins) {
            val lo = gains[max(b - 1, 0)]; val hi = gains[min(b + 1, bins - 1)]
            var g = 0.25f * lo + 0.5f * gains[b] + 0.25f * hi
            val coeff = if (g > gainPrev[b]) 0.8f else 0.3f
            gainPrev[b] += (g - gainPrev[b]) * coeff
            g = gainPrev[b]
            re[b] *= g; im[b] *= g
            if (b in 1 until bins - 1) { re[fftSize - b] *= g; im[fftSize - b] *= g }
            gainSum += g
        }
        lastGainDb = AudioMath.db((gainSum / bins).toFloat() * expanderGain)

        fft(re, im, true)
        for (i in 0 until fftSize) {
            ola[i] += re[i] * window[i] * expanderGain
            olaNorm[i] += window[i] * window[i]
        }
        for (i in 0 until hop) outQueue.addLast(if (olaNorm[i] > 1e-6f) ola[i] / olaNorm[i] else 0f)
        ola.copyInto(ola, 0, hop, fftSize); ola.fill(0f, fftSize - hop, fftSize)
        olaNorm.copyInto(olaNorm, 0, hop, fftSize); olaNorm.fill(0f, fftSize - hop, fftSize)
    }

    /** Iterative radix-2 FFT; inverse includes 1/N scaling. */
    private fun fft(re: FloatArray, im: FloatArray, inverse: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j or bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val ang = (if (inverse) 2.0 else -2.0) * PI / len
            val wr = cos(ang).toFloat(); val wi = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var cwr = 1f; var cwi = 0f
                for (k in 0 until len / 2) {
                    val ur = re[i + k]; val ui = im[i + k]
                    val vr = re[i + k + len / 2] * cwr - im[i + k + len / 2] * cwi
                    val vi = re[i + k + len / 2] * cwi + im[i + k + len / 2] * cwr
                    re[i + k] = ur + vr; im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                    val nwr = cwr * wr - cwi * wi; cwi = cwr * wi + cwi * wr; cwr = nwr
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) for (i in 0 until n) { re[i] = re[i] / n; im[i] = im[i] / n }
    }
}
