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
 *
 * Performance (beta7): the hot path is Float with precomputed twiddle tables and an iterative
 * mixed-radix FFT (1920 = 2^7*3*5, digit-reversed input, no allocation, no trig per butterfly).
 * Scratch buffers live in a [ThreadLocal], so windows may be processed in parallel from several
 * threads; all shared tables are immutable after init. The Double [fft] entry point is kept
 * (same iterative algorithm in Double) for exactness checks.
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

    private val hamming = FloatArray(WINDOW) { (0.54 - 0.46 * cos(2 * PI * it / (WINDOW - 1))).toFloat() }
    private val hammingSq = FloatArray(WINDOW) { hamming[it] * hamming[it] }

    // ---- Precomputed tables (immutable, shared across threads) ----

    // Twiddles W_N^j = exp(-2*pi*i*j/N) stored as cos(2*pi*j/N), sin(2*pi*j/N);
    // forward uses -sin, inverse +sin.
    private val cos1920 = FloatArray(WINDOW) { cos(2 * PI * it / WINDOW).toFloat() }
    private val sin1920 = FloatArray(WINDOW) { sin(2 * PI * it / WINDOW).toFloat() }
    private val cos1920D = DoubleArray(WINDOW) { cos(2 * PI * it / WINDOW) }
    private val sin1920D = DoubleArray(WINDOW) { sin(2 * PI * it / WINDOW) }

    /** FFT size of the fbank path: torchaudio round_to_power_of_two pads 1920 -> 2048. */
    const val FBANK_FFT = 2048
    const val FBANK_BINS = FBANK_FFT / 2 + 1

    private val cos2048 = FloatArray(FBANK_FFT / 2) { cos(2 * PI * it / FBANK_FFT).toFloat() }
    private val sin2048 = FloatArray(FBANK_FFT / 2) { sin(2 * PI * it / FBANK_FFT).toFloat() }
    private val bitRev2048 = IntArray(FBANK_FFT) {
        var r = 0; var v = it
        repeat(11) { r = (r shl 1) or (v and 1); v = v shr 1 }
        r
    }

    /**
     * Mixed-radix digit reversal for 1920 with factor order 2,2,2,2,2,2,2,3,5 (outermost
     * first, as in the old recursive Cooley-Tukey): input element n goes to perm1920[n] so the
     * bottom-up stages below can run in place.
     */
    private val perm1920 = IntArray(WINDOW) { n ->
        val radices = intArrayOf(2, 2, 2, 2, 2, 2, 2, 3, 5)
        var rest = n
        var pos = 0
        var weight = WINDOW
        for (r in radices) {
            weight /= r
            pos += (rest % r) * weight
            rest /= r
        }
        pos
    }

    // Bottom-up stages: (radix, size). Sizes grow 5 -> 15 -> 30 -> ... -> 1920.
    private val stageRadix = intArrayOf(5, 3, 2, 2, 2, 2, 2, 2, 2)
    private val stageSize = intArrayOf(5, 15, 30, 60, 120, 240, 480, 960, 1920)

    // Small DFT matrices for radix 3 and 5: entry [g*r+f] = exp(-2*pi*i*f*g/r), stored as
    // cos / sin(2*pi*f*g/r) with the sign applied per direction, like the twiddle tables.
    private fun dftMatrixCos(r: Int) =
        FloatArray(r * r) { cos(2 * PI * (it / r) * (it % r) / r).toFloat() }
    private fun dftMatrixSin(r: Int) =
        FloatArray(r * r) { sin(2 * PI * (it / r) * (it % r) / r).toFloat() }
    private val dft3Cos = dftMatrixCos(3); private val dft3Sin = dftMatrixSin(3)
    private val dft5Cos = dftMatrixCos(5); private val dft5Sin = dftMatrixSin(5)
    private fun dftMatrixCosD(r: Int) =
        DoubleArray(r * r) { cos(2 * PI * (it / r) * (it % r) / r) }
    private fun dftMatrixSinD(r: Int) =
        DoubleArray(r * r) { sin(2 * PI * (it / r) * (it % r) / r) }
    private val dft3CosD = dftMatrixCosD(3); private val dft3SinD = dftMatrixSinD(3)
    private val dft5CosD = dftMatrixCosD(5); private val dft5SinD = dftMatrixSinD(5)

    /** Reusable per-thread scratch; never shared between threads, so parallel windows are safe. */
    private class Scratch {
        val fftRe = FloatArray(WINDOW); val fftIm = FloatArray(WINDOW)
        val fftReD = DoubleArray(WINDOW); val fftImD = DoubleArray(WINDOW)
        val fbRe = FloatArray(FBANK_FFT); val fbIm = FloatArray(FBANK_FFT)
        val power = FloatArray(FBANK_BINS)
        val frame = FloatArray(WINDOW)
        val tmpRe = FloatArray(5); val tmpIm = FloatArray(5)
        val tmpReD = DoubleArray(5); val tmpImD = DoubleArray(5)
        var logMel = FloatArray(0)
        var delta = FloatArray(0)
        var deltaDelta = FloatArray(0)
        var olaOut = FloatArray(0)
        var olaNorm = FloatArray(0)
        fun ensureFeatures(n: Int) {
            if (logMel.size < n) { logMel = FloatArray(n); delta = FloatArray(n); deltaDelta = FloatArray(n) }
        }
        fun ensureOla(n: Int) {
            if (olaOut.size < n) { olaOut = FloatArray(n); olaNorm = FloatArray(n) }
        }
    }

    private val scratch = object : ThreadLocal<Scratch>() {
        override fun initialValue(): Scratch = Scratch()
    }

    // ---- FFT ----

    /**
     * In-place iterative mixed-radix FFT of size [WINDOW]. Input must already be in
     * digit-reversed order ([perm1920]); output is in natural order. No allocation.
     */
    private fun fft1920Permuted(re: FloatArray, im: FloatArray, inverse: Boolean, s: Scratch) {
        val sign = if (inverse) 1f else -1f
        for (stage in stageRadix.indices) {
            val r = stageRadix[stage]
            val size = stageSize[stage]
            val m = size / r
            val twStep = WINDOW / size
            if (r == 2) {
                var base = 0
                while (base < WINDOW) {
                    for (k in 0 until m) {
                        val i0 = base + k
                        val i1 = i0 + m
                        val t = k * twStep
                        val wr = cos1920[t]; val wi = sign * sin1920[t]
                        val vr = re[i1] * wr - im[i1] * wi
                        val vi = re[i1] * wi + im[i1] * wr
                        re[i1] = re[i0] - vr; im[i1] = im[i0] - vi
                        re[i0] += vr; im[i0] += vi
                    }
                    base += size
                }
            } else {
                val matCos = if (r == 3) dft3Cos else dft5Cos
                val matSin = if (r == 3) dft3Sin else dft5Sin
                val aRe = s.tmpRe; val aIm = s.tmpIm
                var base = 0
                while (base < WINDOW) {
                    for (k in 0 until m) {
                        for (f in 0 until r) {
                            val idx = base + f * m + k
                            val t = (f * k * twStep) % WINDOW
                            val wr = cos1920[t]; val wi = sign * sin1920[t]
                            aRe[f] = re[idx] * wr - im[idx] * wi
                            aIm[f] = re[idx] * wi + im[idx] * wr
                        }
                        for (g in 0 until r) {
                            var sr = 0f; var si = 0f
                            val row = g * r
                            for (f in 0 until r) {
                                val wr = matCos[row + f]; val wi = sign * matSin[row + f]
                                sr += aRe[f] * wr - aIm[f] * wi
                                si += aRe[f] * wi + aIm[f] * wr
                            }
                            val idx = base + g * m + k
                            re[idx] = sr; im[idx] = si
                        }
                    }
                    base += size
                }
            }
        }
    }

    /** Double twin of [fft1920Permuted], for the exact [fft] entry point. */
    private fun fft1920PermutedD(re: DoubleArray, im: DoubleArray, inverse: Boolean, s: Scratch) {
        val sign = if (inverse) 1.0 else -1.0
        for (stage in stageRadix.indices) {
            val r = stageRadix[stage]
            val size = stageSize[stage]
            val m = size / r
            val twStep = WINDOW / size
            if (r == 2) {
                var base = 0
                while (base < WINDOW) {
                    for (k in 0 until m) {
                        val i0 = base + k
                        val i1 = i0 + m
                        val t = k * twStep
                        val wr = cos1920D[t]; val wi = sign * sin1920D[t]
                        val vr = re[i1] * wr - im[i1] * wi
                        val vi = re[i1] * wi + im[i1] * wr
                        re[i1] = re[i0] - vr; im[i1] = im[i0] - vi
                        re[i0] += vr; im[i0] += vi
                    }
                    base += size
                }
            } else {
                val matCos = if (r == 3) dft3CosD else dft5CosD
                val matSin = if (r == 3) dft3SinD else dft5SinD
                val aRe = s.tmpReD; val aIm = s.tmpImD
                var base = 0
                while (base < WINDOW) {
                    for (k in 0 until m) {
                        for (f in 0 until r) {
                            val idx = base + f * m + k
                            val t = (f * k * twStep) % WINDOW
                            val wr = cos1920D[t]; val wi = sign * sin1920D[t]
                            aRe[f] = re[idx] * wr - im[idx] * wi
                            aIm[f] = re[idx] * wi + im[idx] * wr
                        }
                        for (g in 0 until r) {
                            var sr = 0.0; var si = 0.0
                            val row = g * r
                            for (f in 0 until r) {
                                val wr = matCos[row + f]; val wi = sign * matSin[row + f]
                                sr += aRe[f] * wr - aIm[f] * wi
                                si += aRe[f] * wi + aIm[f] * wr
                            }
                            val idx = base + g * m + k
                            re[idx] = sr; im[idx] = si
                        }
                    }
                    base += size
                }
            }
        }
    }

    /** In-place complex FFT, natural order in and out. Fast path for size [WINDOW]. */
    fun fft(re: FloatArray, im: FloatArray, inverse: Boolean) {
        require(im.size == re.size)
        if (re.size == WINDOW) {
            val s = scratch.get()
            for (i in 0 until WINDOW) { s.fftRe[perm1920[i]] = re[i]; s.fftIm[perm1920[i]] = im[i] }
            fft1920Permuted(s.fftRe, s.fftIm, inverse, s)
            s.fftRe.copyInto(re); s.fftIm.copyInto(im)
        } else {
            // Generic fallback (not used by the model path): widen to Double.
            val rd = DoubleArray(re.size) { re[it].toDouble() }
            val id = DoubleArray(im.size) { im[it].toDouble() }
            fft(rd, id, inverse)
            for (i in re.indices) { re[i] = rd[i].toFloat(); im[i] = id[i].toFloat() }
        }
    }

    /** In-place complex FFT in Double, natural order in and out. Fast path for size [WINDOW]. */
    fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        require(im.size == re.size)
        if (re.size == WINDOW) {
            val s = scratch.get()
            for (i in 0 until WINDOW) { s.fftReD[perm1920[i]] = re[i]; s.fftImD[perm1920[i]] = im[i] }
            fft1920PermutedD(s.fftReD, s.fftImD, inverse, s)
            s.fftReD.copyInto(re); s.fftImD.copyInto(im)
        } else {
            fftGeneric(re, im, inverse)
        }
    }

    /** Recursive Cooley-Tukey for arbitrary sizes (fallback only; 1920 never lands here). */
    private fun fftGeneric(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val n = re.size
        if (n == 1) return
        val factor = when {
            n % 2 == 0 -> 2
            n % 3 == 0 -> 3
            n % 5 == 0 -> 5
            else -> n
        }
        if (factor == n) { // prime size: naive DFT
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
        for (f in 0 until factor) fftGeneric(subRe[f], subIm[f], inverse)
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

    /**
     * Iterative radix-2 FFT for the 2048-point fbank path. Input must already be in
     * bit-reversed order ([bitRev2048]); output is in natural order. No allocation.
     */
    private fun fft2048Permuted(re: FloatArray, im: FloatArray) {
        var len = 2
        while (len <= FBANK_FFT) {
            val m = len / 2
            val twStep = FBANK_FFT / len
            var base = 0
            while (base < FBANK_FFT) {
                for (k in 0 until m) {
                    val i0 = base + k
                    val i1 = i0 + m
                    val t = k * twStep
                    val wr = cos2048[t]; val wi = -sin2048[t]
                    val vr = re[i1] * wr - im[i1] * wi
                    val vi = re[i1] * wi + im[i1] * wr
                    re[i1] = re[i0] - vr; im[i1] = im[i0] - vi
                    re[i0] += vr; im[i0] += vi
                }
                base += len
            }
            len = len shl 1
        }
    }

    /** Forward radix-2 FFT of size [FBANK_FFT], natural order in and out. */
    fun fftPow2(re: FloatArray, im: FloatArray) {
        require(re.size == FBANK_FFT && im.size == FBANK_FFT)
        val s = scratch.get()
        for (i in 0 until FBANK_FFT) { s.fbRe[bitRev2048[i]] = re[i]; s.fbIm[bitRev2048[i]] = im[i] }
        fft2048Permuted(s.fbRe, s.fbIm)
        s.fbRe.copyInto(re); s.fbIm.copyInto(im)
    }

    // ---- STFT / iSTFT (center=false: frame t covers [t*HOP, t*HOP+WINDOW), zero-padded tail) ----

    class Spectrum(val frames: Int) {
        val re = Array(frames) { FloatArray(BINS) }
        val im = Array(frames) { FloatArray(BINS) }
    }

    fun stft(samples: FloatArray, scale: Double = 32768.0): Spectrum {
        val frames = frameCount(samples.size)
        val spec = Spectrum(frames)
        val s = scratch.get()
        val re = s.fftRe; val im = s.fftIm
        val scaleF = scale.toFloat()
        for (t in 0 until frames) {
            val start = t * HOP
            val available = minOf(WINDOW, samples.size - start)
            for (i in 0 until available) {
                val p = perm1920[i]
                re[p] = samples[start + i] * scaleF * hamming[i]
                im[p] = 0f
            }
            for (i in available until WINDOW) {
                val p = perm1920[i]
                re[p] = 0f; im[p] = 0f
            }
            fft1920Permuted(re, im, inverse = false, s)
            re.copyInto(spec.re[t], 0, 0, BINS)
            im.copyInto(spec.im[t], 0, 0, BINS)
        }
        return spec
    }

    /** Overlap-add inverse of [stft]; returns exactly [length] samples, divided by [scale]. */
    fun istft(spec: Spectrum, length: Int, scale: Double = 32768.0): FloatArray {
        val s = scratch.get()
        s.ensureOla(length)
        val out = s.olaOut; val norm = s.olaNorm
        out.fill(0f, 0, length); norm.fill(0f, 0, length)
        val re = s.fftRe; val im = s.fftIm
        val invWindow = 1f / WINDOW
        for (t in 0 until spec.frames) {
            val specRe = spec.re[t]; val specIm = spec.im[t]
            for (k in 0 until BINS) {
                val p = perm1920[k]
                re[p] = specRe[k]; im[p] = specIm[k]
            }
            for (k in BINS until WINDOW) { // conjugate symmetry
                val p = perm1920[k]
                re[p] = specRe[WINDOW - k]
                im[p] = -specIm[WINDOW - k]
            }
            fft1920Permuted(re, im, inverse = true, s)
            val start = t * HOP
            val count = minOf(WINDOW, length - start)
            for (i in 0 until count) {
                val idx = start + i
                out[idx] += re[i] * invWindow * hamming[i]
                norm[idx] += hammingSq[i]
            }
        }
        val invScale = (1.0 / scale).toFloat()
        return FloatArray(length) { i ->
            if (norm[i] > 1e-8f) out[i] / norm[i] * invScale else 0f
        }
    }

    /** Applies a real [frames]x[BINS] mask to the magnitude, keeping the noisy phase. */
    fun applyMask(spec: Spectrum, mask: FloatArray) {
        require(mask.size >= spec.frames * BINS)
        for (t in 0 until spec.frames) {
            val base = t * BINS
            val specRe = spec.re[t]; val specIm = spec.im[t]
            for (k in 0 until BINS) {
                val m = mask[base + k]
                specRe[k] *= m
                specIm[k] *= m
            }
        }
    }

    // ---- Kaldi fbank ----

    private fun melScale(freq: Double) = 1127.0 * ln(1.0 + freq / 700.0)

    /**
     * Sparse triangular mel filterbank, torchaudio get_mel_banks style: triangles in the mel
     * domain over FFT bins 0..1023 (last column zero), peak 1, no norm. Each filter keeps only
     * its non-zero span [melStart, melEnd] with the weights for that span.
     */
    private val melStart: IntArray
    private val melEnd: IntArray
    private val melWeights: Array<FloatArray>

    init {
        val lowMel = melScale(20.0)
        val highMel = melScale(RATE / 2.0)
        val melDelta = (highMel - lowMel) / (MEL_BINS + 1)
        val binWidth = RATE.toDouble() / FBANK_FFT
        melStart = IntArray(MEL_BINS)
        melEnd = IntArray(MEL_BINS)
        melWeights = Array(MEL_BINS) { m ->
            val left = lowMel + m * melDelta
            val center = lowMel + (m + 1) * melDelta
            val right = lowMel + (m + 2) * melDelta
            var start = -1
            var end = -1
            val dense = DoubleArray(FBANK_BINS) { k ->
                if (k >= FBANK_FFT / 2) 0.0 else {
                    val mel = melScale(binWidth * k)
                    max(0.0, minOf((mel - left) / (center - left), (right - mel) / (right - center)))
                }
            }
            for (k in dense.indices) if (dense[k] != 0.0) {
                if (start < 0) start = k
                end = k
            }
            if (start < 0) { start = 0; end = -1 }
            melStart[m] = start
            melEnd[m] = end
            FloatArray(maxOf(0, end - start + 1)) { dense[start + it].toFloat() }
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
        val s = scratch.get()
        s.ensureFeatures(frames * MEL_BINS)
        val logMel = s.logMel
        val random = java.util.Random(seed)
        val frame = s.frame
        val re = s.fbRe; val im = s.fbIm
        val power = s.power
        for (t in 0 until frames) {
            val start = t * HOP
            val available = minOf(WINDOW, samples.size - start)
            var mean = 0.0
            for (i in 0 until available) {
                val v = samples[start + i] * 32768.0 + random.nextGaussian()
                frame[i] = v.toFloat()
                mean += v
            }
            for (i in available until WINDOW) {
                val v = random.nextGaussian()
                frame[i] = v.toFloat()
                mean += v
            }
            val meanF = (mean / WINDOW).toFloat()
            var prev = frame[0] - meanF
            for (i in 0 until WINDOW) {
                val v = frame[i] - meanF
                val emphasized = if (i == 0) v - 0.97f * v else v - 0.97f * prev
                prev = v
                val p = bitRev2048[i]
                re[p] = emphasized * hamming[i]
                im[p] = 0f
            }
            for (i in WINDOW until FBANK_FFT) {
                val p = bitRev2048[i]
                re[p] = 0f; im[p] = 0f
            }
            fft2048Permuted(re, im)
            for (k in 0 until FBANK_BINS) power[k] = re[k] * re[k] + im[k] * im[k]
            val base = t * MEL_BINS
            for (m in 0 until MEL_BINS) {
                var energy = 0f
                val weights = melWeights[m]
                var k = melStart[m]
                for (w in weights) energy += w * power[k++]
                logMel[base + m] = ln(max(energy, 1.1920929e-7f))
            }
        }
        deltasFlat(logMel, s.delta, frames, MEL_BINS)
        deltasFlat(s.delta, s.deltaDelta, frames, MEL_BINS)
        val out = FloatArray(frames * FEATURES)
        for (t in 0 until frames) {
            val src = t * MEL_BINS
            val dst = t * FEATURES
            logMel.copyInto(out, dst, src, src + MEL_BINS)
            s.delta.copyInto(out, dst + MEL_BINS, src, src + MEL_BINS)
            s.deltaDelta.copyInto(out, dst + 2 * MEL_BINS, src, src + MEL_BINS)
        }
        return out
    }

    /** torchaudio compute_deltas with win_length=5 on a flat [frames][dims] array, no allocation. */
    private fun deltasFlat(x: FloatArray, out: FloatArray, frames: Int, dims: Int) {
        if (frames == 0) return
        val invDenom = 1f / 10f // 2 * (1^2 + 2^2)
        for (t in 0 until frames) {
            val plus1 = minOf(t + 1, frames - 1) * dims
            val minus1 = maxOf(t - 1, 0) * dims
            val plus2 = minOf(t + 2, frames - 1) * dims
            val minus2 = maxOf(t - 2, 0) * dims
            val base = t * dims
            for (d in 0 until dims) {
                out[base + d] = ((x[plus1 + d] - x[minus1 + d]) +
                    2f * (x[plus2 + d] - x[minus2 + d])) * invDenom
            }
        }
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
