package com.poise.android.rek

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.io.RandomAccessFile
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.cos

/**
 * MossFormer2_SE_48K inference (Beta 21): offline cleanup of the microphone track only.
 * The exported graph takes a fixed 4 s window (496 fbank frames) and returns a spectral mask;
 * longer audio is processed in 4 s windows every 3 s with a 1 s raised-cosine crossfade, the
 * last window end-aligned. Internal/game/call audio is never passed through here.
 */
class MossFormerCleaner(modelFile: File) : AutoCloseable {
    /** Timing/skip counters for the last clean()/cleanFile() run, shown after cleanup. */
    data class Stats(val windows: Int = 0, val skippedSilent: Int = 0,
                     val modelMs: Long = 0, val dspMs: Long = 0, val totalMs: Long = 0) {
        fun summary(): String =
            "MossFormer2: $windows windows ($skippedSilent silent skipped), model ${modelMs} ms, DSP ${dspMs} ms, total ${totalMs} ms"
    }
    var lastStats: Stats = Stats()
        private set
    private var statWindows = 0
    private var statSkipped = 0
    private var statModelNs = 0L
    private var statDspNs = 0L
    private fun resetStats() { statWindows = 0; statSkipped = 0; statModelNs = 0; statDspNs = 0 }
    private fun finishStats(startedNs: Long) {
        lastStats = Stats(statWindows, statSkipped, statModelNs / 1_000_000,
            statDspNs / 1_000_000, (System.nanoTime() - startedNs) / 1_000_000)
    }
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession

    init {
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(6)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            // XNNPACK accelerates ARM CPU inference when available; fall back silently.
            runCatching { addXnnpack(mapOf("intra_op_num_threads" to "6")) }
        }
        session = env.createSession(modelFile.absolutePath, options)
        val input = session.inputInfo.values.firstOrNull()
        check(input != null) { "model has no input" }
    }

    /** Cleans exactly one 4 s window ([MossFormerDsp.MODEL_SAMPLES] samples, 48 kHz mono). */
    fun cleanWindow(samples: FloatArray, valid: Int = samples.size): FloatArray {
        require(samples.size == MossFormerDsp.MODEL_SAMPLES)
        statWindows++
        // Silent windows skip the model entirely: solo recordings are full of pauses and
        // each skipped 4 s window saves a full inference. The window is turned down 20 dB
        // instead of zeroed, and the usual crossfade weights still apply, so joins with
        // neighbouring cleaned windows stay smooth. Thresholds are conservative (peak and
        // RMS both near silence) so quiet speech is never skipped.
        if (isSilentWindow(samples, valid)) {
            statSkipped++
            return FloatArray(samples.size) { samples[it] * SILENT_GAIN }
        }
        val dspStart = System.nanoTime()
        val features = MossFormerDsp.features(samples)
        check(features.size == MossFormerDsp.MODEL_FRAMES * MossFormerDsp.FEATURES) {
            "features ${features.size}"
        }
        val shape = longArrayOf(1, MossFormerDsp.MODEL_FRAMES.toLong(), MossFormerDsp.FEATURES.toLong())
        statDspNs += System.nanoTime() - dspStart
        OnnxTensor.createTensor(env, FloatBuffer.wrap(features), shape).use { tensor ->
            val modelStart = System.nanoTime()
            session.run(mapOf(INPUT_NAME to tensor)).use { result ->
                statModelNs += System.nanoTime() - modelStart
                val dsp2Start = System.nanoTime()
                @Suppress("UNCHECKED_CAST")
                val mask3d = result[0].value as Array<Array<FloatArray>>
                val mask = FloatArray(MossFormerDsp.MODEL_FRAMES * MossFormerDsp.BINS)
                for (t in 0 until MossFormerDsp.MODEL_FRAMES) {
                    mask3d[0][t].copyInto(mask, t * MossFormerDsp.BINS)
                }
                val spec = MossFormerDsp.stft(samples)
                check(spec.frames == MossFormerDsp.MODEL_FRAMES) { "stft frames ${spec.frames}" }
                MossFormerDsp.applyMask(spec, mask)
                val cleaned = MossFormerDsp.istft(spec, samples.size)
                statDspNs += System.nanoTime() - dsp2Start
                return cleaned
            }
        }
    }

    /**
     * Cleans [samples] of any length in memory (preview segments). Short audio is tiled to one
     * window instead of zero-padded, so the model sees real signal at the edges.
     */
    fun clean(samples: FloatArray, cancel: AtomicBoolean = AtomicBoolean(false),
              progress: (Float) -> Unit = {}): FloatArray {
        if (samples.isEmpty()) return samples
        resetStats(); val statsStart = System.nanoTime()
        val starts = windowStarts(samples.size)
        val out = FloatArray(samples.size)
        val weights = FloatArray(samples.size)
        starts.forEachIndexed { index, start ->
            check(!cancel.get()) { "cancelled" }
            val window = FloatArray(MossFormerDsp.MODEL_SAMPLES) { i ->
                // Reflect past the end instead of zero-padding into the model.
                val idx = start + i
                samples[if (idx < samples.size) idx else maxOf(0, 2 * samples.size - 2 - idx)]
            }
            val cleaned = cleanWindow(window, minOf(window.size, samples.size - start))
            for (i in cleaned.indices) {
                val idx = start + i
                if (idx >= samples.size) break
                val w = windowWeight(i, index == 0, index == starts.lastIndex)
                out[idx] += cleaned[i] * w
                weights[idx] += w
            }
            progress((index + 1).toFloat() / starts.size)
        }
        for (i in out.indices) if (weights[i] > 0f) out[i] /= weights[i]
        finishStats(statsStart)
        return out
    }

    /**
     * Streaming version for whole recordings: reads the raw voice WAV, writes the cleaned WAV,
     * holding only one window plus the 1 s overlap in memory. Returns samples written.
     */
    fun cleanFile(rawWav: File, outWav: File, cancel: AtomicBoolean,
                  progress: (Float) -> Unit = {}): Long {
        resetStats(); val statsStart = System.nanoTime()
        val total = WavFiles.samples(rawWav)
        require(total > 0) { MossCleanService.ERR_EMPTY_VOICE_TRACK }
        val starts = windowStarts(total.toInt())
        var written = 0L
        // Overlap accumulator for the region shared with the next window.
        var tail = FloatArray(0)
        var tailWeights = FloatArray(0)
        var tailStart = 0L
        RandomAccessFile(rawWav, "r").use { input ->
            WavWriter(outWav, MossFormerDsp.RATE).use { writer ->
                starts.forEachIndexed { index, start ->
                    check(!cancel.get()) { "cancelled" }
                    val window = readWindow(input, start, total)
                    val valid = minOf(MossFormerDsp.MODEL_SAMPLES.toLong(), total - start).toInt()
                    val cleaned = cleanWindow(window, valid)
                    val isLast = index == starts.lastIndex
                    val acc = FloatArray(valid)
                    val accW = FloatArray(valid)
                    for (i in 0 until valid) {
                        val w = windowWeight(i, index == 0, isLast)
                        acc[i] = cleaned[i] * w
                        accW[i] = w
                    }
                    // Merge the previous window's tail into this window's head.
                    if (tail.isNotEmpty()) {
                        val overlap = minOf(tail.size, valid)
                        for (i in 0 until overlap) {
                            acc[i] += tail[i]
                            accW[i] += tailWeights[i]
                        }
                    }
                    val flush = if (isLast) valid else minOf(STEP, valid)
                    val out = FloatArray(flush) { i -> if (accW[i] > 0f) acc[i] / accW[i] else 0f }
                    writer.write(out)
                    written += flush
                    if (!isLast && valid > flush) {
                        tail = acc.copyOfRange(flush, valid)
                        tailWeights = accW.copyOfRange(flush, valid)
                        tailStart = start.toLong() + flush
                    } else {
                        tail = FloatArray(0); tailWeights = FloatArray(0)
                    }
                    progress((index + 1).toFloat() / starts.size)
                }
            }
        }
        check(written == total) { "wrote $written of $total" }
        finishStats(statsStart)
        return written
    }

    private fun readWindow(input: RandomAccessFile, start: Int, total: Long): FloatArray {
        val window = FloatArray(MossFormerDsp.MODEL_SAMPLES)
        val available = minOf(MossFormerDsp.MODEL_SAMPLES.toLong(), total - start).toInt()
        val bytes = ByteArray(available * 2)
        input.seek(44 + start * 2L)
        input.readFully(bytes)
        for (i in 0 until available) {
            val v = (bytes[i * 2].toInt() and 0xff) or (bytes[i * 2 + 1].toInt() shl 8)
            window[i] = v.toShort() / 32768f
        }
        // Reflect the signal past the end (never zero-pad into the model).
        if (available < window.size && available > 0) {
            for (i in available until window.size) {
                window[i] = window[maxOf(0, 2 * available - 2 - i)]
            }
        }
        return window
    }

    override fun close() {
        runCatching { session.close() }
    }

    companion object {
        const val INPUT_NAME = "fbanks"
        /** Gain for skipped silent windows (-20 dB), matching the live gate floor. */
        const val SILENT_GAIN = 0.05f
        /**
         * True only when the valid part is near silence: AC peak <= -50 dBFS and the
         * loudest 10 ms block RMS <= -58 dBFS. Block RMS (not whole-window RMS) so a
         * short quiet word in 4 s of pause can never be skipped; DC removed per block
         * so offset/hum cannot block skipping forever. Reflected padding past [valid]
         * is ignored.
         */
        fun isSilentWindow(samples: FloatArray, valid: Int = samples.size): Boolean {
            val n = valid.coerceIn(0, samples.size)
            if (n == 0) return true
            val block = MossFormerDsp.RATE / 100
            var i = 0
            while (i < n) {
                val end = minOf(n, i + block)
                var mean = 0.0; var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
                for (j in i until end) { mean += samples[j]; if (samples[j] < lo) lo = samples[j]; if (samples[j] > hi) hi = samples[j] }
                mean /= (end - i)
                val peak = maxOf(hi - mean.toFloat(), mean.toFloat() - lo)
                if (AudioMath.db(peak) > -50f) return false
                var sum = 0.0
                for (j in i until end) { val d = samples[j] - mean; sum += d * d }
                val rms = kotlin.math.sqrt(sum / (end - i)).toFloat()
                if (AudioMath.db(rms) > -58f) return false
                i = end
            }
            return true
        }
        /** Window hop: 3 s, leaving a 1 s crossfade overlap. */
        const val STEP = 7 * MossFormerDsp.RATE / 2 // 3.5 s hop, 0.5 s crossfade: ~14% fewer windows
        const val OVERLAP = MossFormerDsp.MODEL_SAMPLES - STEP

        /**
         * Window starts covering [samples], always STEP apart so the overlap is exactly 1 s.
         * The last window may run past the end; callers tile real signal into the padding and
         * only keep the valid part.
         */
        fun windowStarts(samples: Int): List<Int> {
            if (samples <= MossFormerDsp.MODEL_SAMPLES) return listOf(0)
            val starts = mutableListOf<Int>()
            var start = 0
            while (start + STEP < samples) {
                starts.add(start)
                start += STEP
            }
            starts.add(start)
            return starts
        }

        /** Raised-cosine crossfade weight inside a window (flat in the middle). */
        fun windowWeight(index: Int, first: Boolean, last: Boolean): Float {
            var w = 1f
            if (!first && index < OVERLAP) {
                w *= (0.5 - 0.5 * cos(PI * index / OVERLAP)).toFloat()
            }
            if (!last && index >= MossFormerDsp.MODEL_SAMPLES - OVERLAP) {
                val j = index - (MossFormerDsp.MODEL_SAMPLES - OVERLAP)
                w *= (0.5 + 0.5 * cos(PI * j / OVERLAP)).toFloat()
            }
            return w
        }
    }
}
