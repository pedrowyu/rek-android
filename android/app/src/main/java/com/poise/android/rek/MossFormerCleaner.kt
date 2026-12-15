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
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession

    init {
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(4)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        session = env.createSession(modelFile.absolutePath, options)
        val input = session.inputInfo.values.firstOrNull()
        check(input != null) { "model has no input" }
    }

    /** Cleans exactly one 4 s window ([MossFormerDsp.MODEL_SAMPLES] samples, 48 kHz mono). */
    fun cleanWindow(samples: FloatArray): FloatArray {
        require(samples.size == MossFormerDsp.MODEL_SAMPLES)
        val features = MossFormerDsp.features(samples)
        check(features.size == MossFormerDsp.MODEL_FRAMES * MossFormerDsp.FEATURES) {
            "features ${features.size}"
        }
        val shape = longArrayOf(1, MossFormerDsp.MODEL_FRAMES.toLong(), MossFormerDsp.FEATURES.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(features), shape).use { tensor ->
            session.run(mapOf(INPUT_NAME to tensor)).use { result ->
                @Suppress("UNCHECKED_CAST")
                val mask3d = result[0].value as Array<Array<FloatArray>>
                val mask = FloatArray(MossFormerDsp.MODEL_FRAMES * MossFormerDsp.BINS)
                for (t in 0 until MossFormerDsp.MODEL_FRAMES) {
                    mask3d[0][t].copyInto(mask, t * MossFormerDsp.BINS)
                }
                val spec = MossFormerDsp.stft(samples)
                check(spec.frames == MossFormerDsp.MODEL_FRAMES) { "stft frames ${spec.frames}" }
                MossFormerDsp.applyMask(spec, mask)
                return MossFormerDsp.istft(spec, samples.size)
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
            val cleaned = cleanWindow(window)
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
        return out
    }

    /**
     * Streaming version for whole recordings: reads the raw voice WAV, writes the cleaned WAV,
     * holding only one window plus the 1 s overlap in memory. Returns samples written.
     */
    fun cleanFile(rawWav: File, outWav: File, cancel: AtomicBoolean,
                  progress: (Float) -> Unit = {}): Long {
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
                    val cleaned = cleanWindow(window)
                    val isLast = index == starts.lastIndex
                    val valid = minOf(MossFormerDsp.MODEL_SAMPLES.toLong(), total - start).toInt()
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
        /** Window hop: 3 s, leaving a 1 s crossfade overlap. */
        const val STEP = 3 * MossFormerDsp.RATE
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
