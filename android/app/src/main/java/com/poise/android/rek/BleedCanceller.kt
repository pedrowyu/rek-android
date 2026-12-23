package com.poise.android.rek

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Reference-based speaker-bleed canceller (beta5). Pedro's video duplicated at the start:
 * the phone speaker playing the video/game leaks into the microphone, so the final mix
 * carries the internal track twice — once clean, once delayed/room-colored through the mic.
 * MossFormer2 cannot remove it (it is speech/music, not noise) and Android AEC broke the
 * live denoisers on the A54, so REK now cancels it offline where it owns the exact
 * reference: the internal (and split call) WAV it recorded itself.
 *
 * Two passes over the voice track with an NLMS adaptive FIR per reference: pass 1 only
 * learns the speaker->room->mic path, pass 2 subtracts starting from the learned filter,
 * so even the first second is already cancelled (a single pass converges too slowly and
 * the duplication survived exactly at the beginning). Adaptation slows when the mic block
 * stops correlating with the reference (Pedro speaking over the video = double-talk), and
 * stretches where the bleed dominates the mic get an extra residual duck, so a video-only
 * stretch can never come back doubled. If mic and reference do not correlate at all
 * (headphones), nothing is touched.
 */
object BleedCanceller {
    data class Result(val applied: Boolean, val delayMs: Int, val correlation: Float,
                      val bleedReductionDb: Float) {
        fun summary(): String = if (!applied) "bleed: none detected (corr ${"%.2f".format(correlation)})"
            else "bleed: delay ${delayMs} ms, corr ${"%.2f".format(correlation)}, " +
                "-${"%.0f".format(bleedReductionDb)} dB in mic"
    }

    /** One reference track aligned to the voice timeline. */
    class Ref(val file: File, val offsetUs: Long)

    /**
     * Writes [mic] with speaker bleed from [refs] removed to [target]. Offsets are the
     * video-timeline starts of each track, as in RecordingTracks. Returns what happened;
     * when no bleed is detected [target] is a plain copy and applied=false.
     */
    fun cancelFile(mic: File, micOffsetUs: Long, refs: List<Ref>, rate: Int,
                   target: File, cancel: AtomicBoolean = AtomicBoolean(false),
                   strong: Boolean = false): Result {
        // Beta7: at max media volume (Pedro: 150 leaks, 100 normal) bleed is louder and
        // headset/speaker leakage correlates weaker: lower threshold, deeper duck.
        val minCorr = if (strong) 0.20f else MIN_CORR
        val duck = if (strong) 0.12f else DUCK
        val micSamples = WavFiles.samples(mic)
        if (micSamples <= 0 || refs.isEmpty()) { copy(mic, target); return Result(false, 0, 0f, 0f) }
        val micOffset = micOffsetUs * rate / 1_000_000L
        val readers = refs.map { Mp4Audio.Pcm(it.file, it.offsetUs * rate / 1_000_000L, 0) }
        val micReader = Mp4Audio.Pcm(mic, micOffset, 0)
        try {
            // Delay + correlation per reference from the loudest reference stretch.
            val delays = IntArray(refs.size); val corrs = FloatArray(refs.size)
            var bestCorr = 0f; var bestDelay = 0
            for (r in refs.indices) {
                val (d, c) = estimateDelay(micReader, micOffset, micSamples, readers[r], rate)
                delays[r] = d; corrs[r] = c
                if (c > bestCorr) { bestCorr = c; bestDelay = d }
            }
            if (bestCorr < minCorr) { copy(mic, target); return Result(false, bestDelay * 1000 / rate, bestCorr, 0f) }

            val filters = refs.indices.map { if (corrs[it] >= minCorr) Nlms(TAPS) else null }
            // Pass 1: learn only (first up to 90 s is plenty for the room path).
            runPass(micReader, micOffset, minOf(micSamples, rate * 90L), readers, delays,
                filters, rate, null, cancel)
            // Pass 2: subtract from the learned filter, adapting slowly.
            var micEnergy = 0.0; var outEnergy = 0.0; var counted = 0L
            WavWriter(target, rate).use { writer ->
                runPass(micReader, micOffset, micSamples, readers, delays, filters, rate,
                    writer, cancel, duck) { micBlock, outBlock, refLevel ->
                    // Reduction measured where the reference is loud (bleed stretches).
                    if (refLevel > 0.02f) {
                        for (i in micBlock.indices) {
                            micEnergy += micBlock[i].toDouble() * micBlock[i]
                            outEnergy += outBlock[i].toDouble() * outBlock[i]
                        }
                        counted += micBlock.size
                    }
                }
            }
            val reduction = if (counted > 0 && outEnergy > 0)
                (10 * kotlin.math.log10(micEnergy / outEnergy)).toFloat().coerceIn(0f, 40f) else 0f
            return Result(true, bestDelay * 1000 / rate, bestCorr, reduction)
        } finally {
            micReader.close(); readers.forEach { it.close() }
        }
    }

    private fun copy(from: File, to: File) {
        from.inputStream().use { i -> to.outputStream().use { o -> i.copyTo(o, 1 shl 20) } }
    }

    /**
     * Lag (samples, >= 0) by which the reference must be delayed to match the mic bleed,
     * plus the normalized correlation at that lag. Envelope correlation at 1 ms hop over
     * the loudest 20 s of reference, refined by waveform correlation +-2 ms.
     */
    internal fun estimateDelay(mic: Mp4Audio.Pcm, micOffset: Long, micSamples: Long,
                               ref: Mp4Audio.Pcm, rate: Int): Pair<Int, Float> {
        val hop = (rate / 1000).coerceAtLeast(1)
        val maxLagBlocks = 300 // 300 ms: output latency + air + room
        // Loudest 20 s window of the reference on the mic timeline.
        val winBlocks = 20_000
        val totalBlocks = (micSamples / hop).toInt()
        if (totalBlocks < 100) return 0 to 0f
        val refEnv = FloatArray(totalBlocks); val micEnv = FloatArray(totalBlocks)
        for (b in 0 until totalBlocks) {
            val t = micOffset + b.toLong() * hop
            var sr = 0f; var sm = 0f
            var i = 0
            while (i < hop) { sr += abs(ref.at(t + i)); sm += abs(mic.at(t + i)); i += 4 }
            refEnv[b] = sr; micEnv[b] = sm
        }
        var bestStart = 0; var bestSum = -1f; var run = 0f
        for (b in 0 until totalBlocks) {
            run += refEnv[b]
            if (b >= winBlocks) run -= refEnv[b - winBlocks]
            if (b >= winBlocks - 1 && run > bestSum) { bestSum = run; bestStart = b - winBlocks + 1 }
        }
        val from = if (totalBlocks > winBlocks) bestStart else 0
        val len = minOf(winBlocks, totalBlocks - from)
        fun mean(e: FloatArray, start: Int, n: Int): Float {
            var s = 0f; for (i in 0 until n) s += e[start + i]; return if (n > 0) s / n else 0f
        }
        val micMean = mean(micEnv, from, len)
        var micVar = 0.0
        for (i in 0 until len) { val d = micEnv[from + i] - micMean; micVar += d.toDouble() * d }
        if (micVar <= 0) return 0 to 0f
        var bestLag = 0; var bestCorr = -1f
        for (lag in 0..maxLagBlocks) {
            val start = from - lag
            if (start < 0) continue
            val refMean = mean(refEnv, start, len)
            var cov = 0.0; var refVar = 0.0
            for (i in 0 until len) {
                val d = refEnv[start + i] - refMean
                cov += d * (micEnv[from + i] - micMean); refVar += d.toDouble() * d
            }
            if (refVar <= 0) continue
            val corr = (cov / sqrt(refVar * micVar)).toFloat()
            if (corr > bestCorr) { bestCorr = corr; bestLag = lag }
        }
        // Waveform refinement around the envelope lag on up to 4 s of the same window.
        val approx = bestLag * hop
        val segStart = micOffset + from.toLong() * hop
        val segLen = minOf(rate * 4, len * hop)
        var bestFine = approx; var bestFineCorr = -1f
        var micE = 0.0
        for (i in 0 until segLen) { val m = mic.at(segStart + i) / 32768.0; micE += m * m }
        if (micE > 0) {
            for (lag in maxOf(0, approx - 2 * hop)..approx + 2 * hop) {
                var cov = 0.0; var refE = 0.0
                var i = 0
                while (i < segLen) {
                    val r = ref.at(segStart + i - lag) / 32768.0
                    cov += r * (mic.at(segStart + i) / 32768.0); refE += r * r
                    i += 2
                }
                if (refE <= 0) continue
                val corr = (cov / sqrt(refE * micE * 2)).toFloat() // i step 2 halves refE only approx
                if (corr > bestFineCorr) { bestFineCorr = corr; bestFine = lag }
            }
        }
        // Envelope correlation is the honest bleed detector; waveform corr can be low
        // after room coloring even when bleed is obvious.
        return bestFine to bestCorr.coerceAtLeast(0f)
    }

    private fun runPass(mic: Mp4Audio.Pcm, micOffset: Long, samples: Long,
                        refs: List<Mp4Audio.Pcm>, delays: IntArray,
                        filters: List<Nlms?>, rate: Int, writer: WavWriter?,
                        cancel: AtomicBoolean, duck: Float = DUCK,
                        measure: ((FloatArray, FloatArray, Float) -> Unit)? = null) {
        val block = 480 // 10 ms
        val micBlock = FloatArray(block)
        val refBlocks = refs.map { FloatArray(block) }
        var pos = 0L
        var duckGain = 1f
        while (pos < samples) {
            check(!cancel.get()) { "cancelled" }
            val n = minOf(block.toLong(), samples - pos).toInt()
            for (i in 0 until n) micBlock[i] = mic.at(micOffset + pos + i) / 32768f
            var refLevel = 0f
            for (r in refs.indices) {
                if (filters[r] == null) continue
                for (i in 0 until n)
                    refBlocks[r][i] = refs[r].at(micOffset + pos + i - delays[r]) / 32768f
                refLevel = maxOf(refLevel, AudioMath.rms(refBlocks[r].copyOf(n)))
            }
            val out = FloatArray(n) { micBlock[it] }
            for (r in refs.indices) {
                val f = filters[r] ?: continue
                // Double-talk guard: learn fast only in bleed-dominant blocks (mic looks
                // like the ref); while Pedro speaks over it, adaptation nearly freezes so
                // the filter cannot learn to cancel his voice out of broadband reference.
                val corr = blockCorrelation(micBlock, refBlocks[r], n)
                val stepScale = if (writer == null) (if (corr > 0.65f) 1f else 0.02f)
                    else (corr * 0.2f).coerceIn(0.005f, 0.12f)
                f.process(out, refBlocks[r], n, stepScale)
            }
            if (writer != null) {
                // Residual duck: reference loud, mic mostly bleed (cancelled output far
                // below raw mic) and Pedro not speaking over it -> push the rest down so
                // the video/game can never be heard twice in those stretches.
                val micRms = AudioMath.rms(micBlock.copyOf(n))
                val outRms = AudioMath.rms(out)
                val bleedDominant = refLevel > 0.02f && micRms > 0.004f && outRms < micRms * 0.55f
                val target = if (bleedDominant) duck else 1f
                val coeff = if (target < duckGain) 0.25f else 0.06f // fast duck, slow release
                duckGain += (target - duckGain) * coeff
                if (duckGain < 0.999f) for (i in 0 until n) out[i] *= duckGain
                measure?.invoke(micBlock.copyOf(n), out, refLevel)
                writer.write(out)
            }
            pos += n
        }
    }

    internal fun blockCorrelation(a: FloatArray, b: FloatArray, n: Int): Float {
        var cov = 0.0; var ea = 0.0; var eb = 0.0
        for (i in 0 until n) { cov += a[i].toDouble() * b[i]; ea += a[i].toDouble() * a[i]; eb += b[i].toDouble() * b[i] }
        if (ea <= 0 || eb <= 0) return 0f
        return abs((cov / sqrt(ea * eb)).toFloat())
    }

    const val TAPS = 512            // 10.7 ms of room path after the bulk delay
    const val MIN_CORR = 0.30f      // below this: headphones / no bleed, touch nothing
    const val DUCK = 0.25f          // -12 dB residual duck in bleed-only stretches

    /** NLMS adaptive FIR. Pure, unit-tested with synthetic bleed. */
    class Nlms(private val taps: Int = TAPS, private val step: Float = 0.30f) {
        val coeffs = FloatArray(taps)
        private val history = FloatArray(taps)
        private var head = 0
        private var power = 1e-6f

        /** Subtracts the estimated bleed of [ref] from [mic] in place (first [n] samples). */
        fun process(mic: FloatArray, ref: FloatArray, n: Int = mic.size, stepScale: Float = 1f) {
            val mu = step * stepScale
            for (i in 0 until n) {
                history[head] = ref[i]
                power += (ref[i] * ref[i] - power) / taps
                var est = 0f
                var idx = head
                for (k in 0 until taps) {
                    est += coeffs[k] * history[idx]
                    idx = if (idx == 0) taps - 1 else idx - 1
                }
                val err = mic[i] - est
                mic[i] = err
                val g = mu * err / (taps * power + 1e-6f)
                idx = head
                for (k in 0 until taps) {
                    coeffs[k] = coeffs[k] * LEAK + g * history[idx]
                    idx = if (idx == 0) taps - 1 else idx - 1
                }
                head = if (head + 1 == taps) 0 else head + 1
            }
        }
        companion object { const val LEAK = 0.99998f }
    }
}
