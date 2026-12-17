package com.poise.android.rek

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin front/back end for MossFormer2_SE_48K (Beta 21), matching ClearerVoice-Studio:
 * Kaldi fbank (60 mel bins, 40 ms frame, 8 ms shift, Hamming, dither 1.0 in the x32768 domain)
 * plus delta and delta-delta = 180 features, and STFT/iSTFT with FFT 1920, hop 384, Hamming
 * window (periodic=false, center=false), 961 bins. The network predicts a real mask that
 * multiplies the STFT magnitude; phase comes from the noisy signal. No Android dependencies so
 * the math is unit-testable on the JVM.
 */
object MossFormerDsp {
    const val RATE = 48000
    const val WINDOW = 1920          // 40 ms
    const val HOP = 384              // 8 ms
    const val BINS = WINDOW / 2 + 1  // 961
    const val MEL_BINS = 60
    const val FEATURES = MEL_BINS * 3
    /** Frames the exported ONNX graph takes: a fixed 4 s window (192000 samples). */
    const val MODEL_FRAMES = 496
    const val MODEL_SAMPLES = 192000

    /** Frames for [samples] with snip_edges=true framing: 192000 samples -> exactly 496. */
    fun frameCount(samples: Int): Int =
        if (samples < WINDOW) 0 else 1 + (samples - WINDOW) / HOP

    private val hamming = DoubleArray(WINDOW) { 0.54 - 0.46 * cos(2 * PI * it / (WINDOW - 1)) }

    // ---- FFT (mixed radix: 1920 = 2^7 * 3 * 5, handled by Bluestein-free naive DFT on factors) ----

    /** In-place complex FFT for any size via Cooley-Tukey factorization (2/3/5 and generic). */
    fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val n = re.size
        require(im.size == n)
        if (n == 1) return
        val factor = when {
            n % 2 == 0 -> 2
            n % 3 == 0 -> 3
            n % 5 == 0 -> 5
            else -> n
        }
        if (factor == n) { // prime size: naive DFT (does not happen for 1920)
            val outRe = DoubleArray(n); val outIm = DoubleArray(n)
            for (k in 0 until n) {
                var sr = 0.0; var si = 0.0
                for (t in 0 until n) {
                    val ang = (if (inverse) 2 else -2) * PI * k * t / n
                    val c = cos(ang); val s = sin(ang)
                    sr += re[t] * c - im[t] * s
                    si += re[t] * s + im[t] * c
                }
                outRe[k] = sr; outIm[k] = si
            }
            outRe.copyInto(re); outIm.copyInto(im)
            return
        }
        val m = n / factor
        val subRe = Array(factor) { DoubleArray(m) }
        val subIm = Array(factor) { DoubleArray(m) }
        for (f in 0 until factor) for (i in 0 until m) {
            subRe[f][i] = re[i * factor + f]
            subIm[f][i] = im[i * factor + f]
        }
        for (f in 0 until factor) fft(subRe[f], subIm[f], inverse)
        val sign = if (inverse) 1.0 else -1.0
        for (k in 0 until n) {
            val km = k % m
            var sr = 0.0; var si = 0.0
            for (f in 0 until factor) {
                val ang = sign * 2 * PI * f * k / n
                val c = cos(ang); val s = sin(ang)
                sr += subRe[f][km] * c - subIm[f][km] * s
                si += subRe[f][km] * s + subIm[f][km] * c
            }
            re[k] = sr; im[k] = si
        }
    }

    /** Iterative radix-2 FFT for the 2048-point fbank path (no per-call allocation). */
    fun fftPow2(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                var tmp = re[i]; re[i] = re[j]; re[j] = tmp
                tmp = im[i]; im[i] = im[j]; im[j] = tmp
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cwr = 1.0; var cwi = 0.0
                for (k in 0 until len / 2) {
                    val ur = re[i + k]; val ui = im[i + k]
                    val vr = re[i + k + len / 2] * cwr - im[i + k + len / 2] * cwi
                    val vi = re[i + k + len / 2] * cwi + im[i + k + len / 2] * cwr
                    re[i + k] = ur + vr; im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                    val nextWr = cwr * wr - cwi * wi
                    cwi = cwr * wi + cwi * wr
                    cwr = nextWr
                }
                i += len
            }
            len = len shl 1
        }
    }

    // ---- STFT / iSTFT (center=false: frame t covers [t*HOP, t*HOP+WINDOW), zero-padded tail) ----

    class Spectrum(val frames: Int) {
        val re = Array(frames) { DoubleArray(BINS) }
        val im = Array(frames) { DoubleArray(BINS) }
    }

    fun stft(samples: FloatArray, scale: Double = 32768.0): Spectrum {
        val frames = frameCount(samples.size)
        val spec = Spectrum(frames)
        val re = DoubleArray(WINDOW); val im = DoubleArray(WINDOW)
        for (t in 0 until frames) {
            val start = t * HOP
            for (i in 0 until WINDOW) {
                val idx = start + i
                re[i] = if (idx < samples.size) samples[idx] * scale * hamming[i] else 0.0
                im[i] = 0.0
            }
            fft(re, im, inverse = false)
            re.copyInto(spec.re[t], 0, 0, BINS)
            im.copyInto(spec.im[t], 0, 0, BINS)
        }
        return spec
    }

    /** Overlap-add inverse of [stft]; returns exactly [length] samples, divided by [scale]. */
    fun istft(spec: Spectrum, length: Int, scale: Double = 32768.0): FloatArray {
        val out = DoubleArray(length)
        val norm = DoubleArray(length)
        val re = DoubleArray(WINDOW); val im = DoubleArray(WINDOW)
        for (t in 0 until spec.frames) {
            for (k in 0 until BINS) { re[k] = spec.re[t][k]; im[k] = spec.im[t][k] }
            for (k in BINS until WINDOW) { // conjugate symmetry
                re[k] = spec.re[t][WINDOW - k]
                im[k] = -spec.im[t][WINDOW - k]
            }
            fft(re, im, inverse = true)
            val start = t * HOP
            for (i in 0 until WINDOW) {
                val idx = start + i
                if (idx >= length) break
                out[idx] += re[i] / WINDOW * hamming[i]
                norm[idx] += hamming[i] * hamming[i]
            }
        }
        return FloatArray(length) { i ->
            if (norm[i] > 1e-8) (out[i] / norm[i] / scale).toFloat() else 0f
        }
    }

    /** Applies a real [frames]x[BINS] mask to the magnitude, keeping the noisy phase. */
    fun applyMask(spec: Spectrum, mask: FloatArray) {
        require(mask.size >= spec.frames * BINS)
        for (t in 0 until spec.frames) {
            val base = t * BINS
            for (k in 0 until BINS) {
                val m = mask[base + k].toDouble()
                spec.re[t][k] *= m
                spec.im[t][k] *= m
            }
        }
    }

    // ---- Kaldi fbank ----

    private fun melScale(freq: Double) = 1127.0 * ln(1.0 + freq / 700.0)
    private fun invMelScale(mel: Double) = 700.0 * (kotlin.math.exp(mel / 1127.0) - 1.0)

    /** FFT size of the fbank path: torchaudio round_to_power_of_two pads 1920 -> 2048. */
    const val FBANK_FFT = 2048
    const val FBANK_BINS = FBANK_FFT / 2 + 1

    /**
     * Triangular mel filterbank [MEL_BINS][FBANK_BINS], torchaudio get_mel_banks style:
     * triangles in the mel domain over FFT bins 0..1023 (last column zero), peak 1, no norm.
     */
    val melFilters: Array<DoubleArray> by lazy {
        val lowMel = melScale(20.0)
        val highMel = melScale(RATE / 2.0)
        val melDelta = (highMel - lowMel) / (MEL_BINS + 1)
        val binWidth = RATE.toDouble() / FBANK_FFT
        Array(MEL_BINS) { m ->
            val left = lowMel + m * melDelta
            val center = lowMel + (m + 1) * melDelta
            val right = lowMel + (m + 2) * melDelta
            DoubleArray(FBANK_BINS) { k ->
                if (k >= FBANK_FFT / 2) 0.0 else {
                    val mel = melScale(binWidth * k)
                    max(0.0, minOf((mel - left) / (center - left), (right - mel) / (right - center)))
                }
            }
        }
    }

    /**
     * Log mel filterbank + delta + delta-delta for [samples] (float, -1..1), as a flat
     * [frames][FEATURES] array. Mirrors torchaudio.compliance.kaldi.fbank with dither=1.0 in the
     * x32768 domain (fixed-seed Gaussian so results are reproducible), DC removal and 0.97
     * pre-emphasis per frame, then compute_deltas (window 5) twice.
     */
    fun features(samples: FloatArray, seed: Long = 42L): FloatArray {
        val frames = frameCount(samples.size)
        val logMel = Array(frames) { DoubleArray(MEL_BINS) }
        val random = java.util.Random(seed)
        val frame = DoubleArray(WINDOW)
        val re = DoubleArray(FBANK_FFT); val im = DoubleArray(FBANK_FFT)
        for (t in 0 until frames) {
            val start = t * HOP
            var mean = 0.0
            for (i in 0 until WINDOW) {
                val idx = start + i
                val v = (if (idx < samples.size) samples[idx] * 32768.0 else 0.0) + random.nextGaussian()
                frame[i] = v
                mean += v
            }
            mean /= WINDOW
            var prev = frame[0] - mean
            for (i in 0 until WINDOW) {
                val v = frame[i] - mean
                val emphasized = if (i == 0) v - 0.97 * v else v - 0.97 * prev
                prev = v
                re[i] = emphasized * hamming[i]
                im[i] = 0.0
            }
            for (i in WINDOW until FBANK_FFT) { re[i] = 0.0; im[i] = 0.0 }
            fftPow2(re, im)
            for (m in 0 until MEL_BINS) {
                var energy = 0.0
                val filter = melFilters[m]
                for (k in 0 until FBANK_BINS) {
                    val w = filter[k]
                    if (w != 0.0) energy += w * (re[k] * re[k] + im[k] * im[k])
                }
                logMel[t][m] = ln(max(energy, 1.1920929e-7))
            }
        }
        val delta = deltas(logMel)
        val deltaDelta = deltas(delta)
        val out = FloatArray(frames * FEATURES)
        for (t in 0 until frames) {
            val base = t * FEATURES
            for (m in 0 until MEL_BINS) {
                out[base + m] = logMel[t][m].toFloat()
                out[base + MEL_BINS + m] = delta[t][m].toFloat()
                out[base + 2 * MEL_BINS + m] = deltaDelta[t][m].toFloat()
            }
        }
        return out
    }

    /** torchaudio compute_deltas with win_length=5: slope over ±2 frames, edge replication. */
    fun deltas(x: Array<DoubleArray>): Array<DoubleArray> {
        if (x.isEmpty()) return x
        val frames = x.size; val dims = x[0].size
        val denom = 2.0 * (1 * 1 + 2 * 2)
        return Array(frames) { t ->
            DoubleArray(dims) { d ->
                var sum = 0.0
                for (n in 1..2) {
                    val plus = x[minOf(t + n, frames - 1)][d]
                    val minus = x[maxOf(t - n, 0)][d]
                    sum += n * (plus - minus)
                }
                sum / denom
            }
        }
    }

    fun rms(samples: FloatArray, from: Int = 0, to: Int = samples.size): Double {
        if (to <= from) return 0.0
        var sum = 0.0
        for (i in from until to) sum += samples[i].toDouble() * samples[i]
        return sqrt(sum / (to - from))
    }
}
