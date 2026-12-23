package com.poise.android.rek

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.io.RandomAccessFile
import java.nio.FloatBuffer
import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * MossFormer2_SE_48K inference (Beta 21): offline cleanup of the microphone track only.
 * The exported graph takes a fixed 4 s window (496 fbank frames) and returns a spectral mask;
 * longer audio is processed in 4 s windows every 3.5 s with a 0.5 s raised-cosine crossfade,
 * the last window end-aligned. Internal/game/call audio is never passed through here.
 *
 * Beta7 speed work:
 * - Hop stays 3.5 s. A 3.75 s hop would cut only ~6.7% of windows but halve the crossfade
 *   to 0.25 s, leaving model edge artifacts / hiss-level steps between windows much less
 *   room to blend — a bad trade for a seam every 3.75 s.
 * - Windows run on up to 2 parallel lanes, each with its OWN ONNX session and 3 intra-op
 *   threads (3+3 instead of one session with 6). The Kotlin DSP (fbank/STFT/iSTFT) is
 *   per-window too, so it parallelizes fully; the model gains from two independent graphs
 *   not sharing intra-op barriers. Expected wall-clock gain ~1.3–1.8x on an 8-core phone,
 *   less once thermals bite — not 2x, the thread budget is unchanged.
 * - The second session is created lazily, only when a second model window is actually
 *   running, and any failure (including OOM: a second session may duplicate the ~94 MB
 *   of weights plus activations) falls back to sequential work on the primary session.
 *   At most [MAX_IN_FLIGHT] windows are loaded/buffered, and results are always emitted
 *   (written) strictly in window order.
 * - Silent windows and stationary noise-only windows (see [classify]) skip the model and
 *   are gated down instead, so only stretches that may contain voice pay inference.
 * - [scanPlan] classifies windows up front (exact, or sampled for a UI estimate) so the
 *   caller can show a time estimate based on non-skipped windows before starting.
 */
class MossFormerCleaner(modelFile: File, parallel: Boolean = true) : AutoCloseable {
    /** Timing/skip counters for the last clean()/cleanFile() run, shown after cleanup. */
    data class Stats(val windows: Int = 0, val skippedSilent: Int = 0,
                     val skippedNoiseOnly: Int = 0, val lanes: Int = 1,
                     val modelMs: Long = 0, val dspMs: Long = 0, val totalMs: Long = 0) {
        /** Windows that actually ran the model. */
        val modelWindows: Int get() = windows - skippedSilent - skippedNoiseOnly
        fun summary(): String =
            "MossFormer2: $windows windows ($skippedSilent silent + $skippedNoiseOnly noise-only skipped, " +
                "$lanes lane(s)), model ${modelMs} ms, DSP ${dspMs} ms, total ${totalMs} ms"
        // modelMs/dspMs are summed across lanes (CPU time), totalMs is wall clock.
    }

    /** What a window needs: nothing (silence), just a gate (stationary noise), or the model. */
    enum class WindowKind { SILENT, NOISE_ONLY, MODEL }

    /**
     * Window census of a voice track, from [scanPlan]. [kinds] is set only for an exact
     * scan; a sampled plan scales the counts and is only good for a time estimate.
     */
    data class Plan(val windows: Int, val silent: Int, val noiseOnly: Int,
                    val sampled: Boolean, val kinds: List<WindowKind>? = null) {
        val modelWindows: Int get() = (windows - silent - noiseOnly).coerceAtLeast(0)
        /** Rough cleanup time at [msPerModelWindow] effective wall ms per model window. */
        fun estimateMs(msPerModelWindow: Long): Long = modelWindows * msPerModelWindow
    }

    /** Progress with counts, for an ETA based on model windows actually done. */
    data class Progress(val doneWindows: Int, val totalWindows: Int,
                        val modelDone: Int, val modelTotal: Int?,
                        val etaSeconds: Long?)

    var lastStats: Stats = Stats()
        private set
    private val statWindows = AtomicInteger(0)
    private val statSkippedSilent = AtomicInteger(0)
    private val statSkippedNoise = AtomicInteger(0)
    private val statModelNs = AtomicLong(0)
    private val statDspNs = AtomicLong(0)
    private val statLanes = AtomicInteger(1)
    private fun resetStats() {
        statWindows.set(0); statSkippedSilent.set(0); statSkippedNoise.set(0)
        statModelNs.set(0); statDspNs.set(0); statLanes.set(1)
    }
    private fun finishStats(startedNs: Long) {
        lastStats = Stats(statWindows.get(), statSkippedSilent.get(), statSkippedNoise.get(),
            statLanes.get(), statModelNs.get() / 1_000_000,
            statDspNs.get() / 1_000_000, (System.nanoTime() - startedNs) / 1_000_000)
    }

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val modelPath: String = modelFile.absolutePath
    private val cores: Int = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    /** 2 lanes only where 3+3 threads fit; small phones keep one wider session. */
    private val maxLanes: Int = if (parallel && cores >= 6) 2 else 1
    private val threadsPerLane: Int =
        if (maxLanes == 2) 3 else cores.coerceIn(2, 6)

    /** One ONNX session = one lane. Sessions are never shared between lane threads. */
    private inner class Lane(val session: OrtSession)

    private val sessions: MutableList<OrtSession> =
        Collections.synchronizedList(mutableListOf<OrtSession>())
    private val primaryLane: Lane
    /** Second lane, created lazily once and reused across runs of this cleaner. */
    @Volatile private var secondLane: Lane? = null
    private val primaryClaimed = AtomicBoolean(false)
    private val parallelFailed = AtomicBoolean(false)
    private val threadLane = ThreadLocal<Lane>()

    init {
        primaryLane = Lane(createSession(threadsPerLane))
        val input = primaryLane.session.inputInfo.values.firstOrNull()
        check(input != null) { "model has no input" }
    }

    private fun createSession(threads: Int): OrtSession {
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            // XNNPACK accelerates ARM CPU inference when available; fall back silently.
            runCatching { addXnnpack(mapOf("intra_op_num_threads" to threads.toString())) }
        }
        val session = env.createSession(modelPath, options)
        sessions.add(session)
        return session
    }

    /**
     * Lane for a pool thread: the first claims the primary session, the second lazily
     * creates its own. If that creation fails (memory above all), every later window
     * falls back to the primary session, serialized on its lock — slower, never a crash.
     */
    private fun laneForPoolThread(): Lane {
        threadLane.get()?.let { return it }
        val lane = when {
            parallelFailed.get() -> primaryLane
            primaryClaimed.compareAndSet(false, true) -> primaryLane
            else -> secondLane?.also { statLanes.set(2) } ?: try {
                Lane(createSession(threadsPerLane)).also { secondLane = it; statLanes.set(2) }
            } catch (e: Exception) {
                parallelFailed.set(true); primaryLane
            } catch (e: OutOfMemoryError) {
                parallelFailed.set(true); primaryLane
            }
        }
        threadLane.set(lane)
        return lane
    }

    /** Cleans exactly one 4 s window ([MossFormerDsp.MODEL_SAMPLES] samples, 48 kHz mono). */
    fun cleanWindow(samples: FloatArray, valid: Int = samples.size): FloatArray {
        require(samples.size == MossFormerDsp.MODEL_SAMPLES)
        return processWindow(primaryLane, samples, classify(samples, valid))
    }

    private fun processWindow(lane: Lane, samples: FloatArray, kind: WindowKind): FloatArray {
        statWindows.incrementAndGet()
        if (kind != WindowKind.MODEL) {
            // Skipped windows are gated down instead of zeroed, and the usual crossfade
            // weights still apply, so joins with neighbouring cleaned windows stay smooth.
            if (kind == WindowKind.SILENT) statSkippedSilent.incrementAndGet()
            else statSkippedNoise.incrementAndGet()
            return FloatArray(samples.size) { samples[it] * SILENT_GAIN }
        }
        // The primary session is also the fallback lane; its lock keeps a fallback from
        // ever running it concurrently with the thread that claimed it. Uncontended in
        // normal parallel use, so it costs nothing.
        return if (lane === primaryLane) synchronized(primaryLane) { runModel(lane, samples) }
               else runModel(lane, samples)
    }

    private fun runModel(lane: Lane, samples: FloatArray): FloatArray {
        val dspStart = System.nanoTime()
        val features = MossFormerDsp.features(samples)
        check(features.size == MossFormerDsp.MODEL_FRAMES * MossFormerDsp.FEATURES) {
            "features ${features.size}"
        }
        val shape = longArrayOf(1, MossFormerDsp.MODEL_FRAMES.toLong(), MossFormerDsp.FEATURES.toLong())
        statDspNs.addAndGet(System.nanoTime() - dspStart)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(features), shape).use { tensor ->
            val modelStart = System.nanoTime()
            lane.session.run(mapOf(INPUT_NAME to tensor)).use { result ->
                statModelNs.addAndGet(System.nanoTime() - modelStart)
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
                statDspNs.addAndGet(System.nanoTime() - dsp2Start)
                return cleaned
            }
        }
    }

    /**
     * Shared window engine for [clean]/[cleanFile]: [load] runs on the calling thread
     * (cheap file reads / copies, ahead of the lanes), model windows run on the lane
     * pool when worthwhile, and [emit] is called strictly in window order on the
     * calling thread. Skipped windows never touch the pool, so an all-pause recording
     * never creates the second session. Cancellation is checked between windows; a
     * window already in the model finishes first (same as the old sequential loop),
     * and the pool is always drained before returning so [close] can never race a
     * session still in use.
     */
    private fun runWindows(
        starts: List<Int>,
        kinds: List<WindowKind>?,
        cancel: AtomicBoolean,
        progress: (Float) -> Unit,
        onProgress: ((Progress) -> Unit)?,
        load: (Int) -> Pair<FloatArray, Int>,
        emit: (Int, FloatArray) -> Unit
    ) {
        val modelTotal = kinds?.count { it == WindowKind.MODEL }
        val usePool = maxLanes == 2 && starts.size >= 4 && (modelTotal == null || modelTotal >= 2)
        val startedNs = System.nanoTime()
        var done = 0
        var modelDone = 0
        fun report(kind: WindowKind) {
            done++
            if (kind == WindowKind.MODEL) modelDone++
            progress(done.toFloat() / starts.size)
            if (onProgress != null) {
                // ETA from measured rate, but only once enough model windows are out
                // that lane startup no longer skews it; until then the caller keeps
                // showing its pre-start estimate.
                val eta = if (modelTotal != null && modelDone >= 4 && modelDone < modelTotal) {
                    val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000
                    elapsedMs / modelDone * (modelTotal - modelDone) / 1000
                } else if (modelTotal != null && modelDone >= modelTotal) 0L else null
                onProgress(Progress(done, starts.size, modelDone, modelTotal, eta))
            }
        }
        if (!usePool) {
            for (index in starts.indices) {
                check(!cancel.get()) { "cancelled" }
                val (window, valid) = load(index)
                val kind = kinds?.get(index) ?: classify(window, valid)
                emit(index, processWindow(primaryLane, window, kind))
                report(kind)
            }
            return
        }
        primaryClaimed.set(false)
        val pool = Executors.newFixedThreadPool(maxLanes) { runnable ->
            Thread(runnable, "REK moss lane").apply { isDaemon = true }
        }
        // Bounded look-ahead: at most MAX_IN_FLIGHT windows loaded/buffered at once
        // (~0.75 MB each way per window), however long the recording is.
        val queue = ArrayDeque<Pair<WindowKind, Future<FloatArray>>>()
        var nextEmit = 0
        fun emitOldest() {
            val (kind, future) = queue.removeFirst()
            val cleaned = try {
                future.get()
            } catch (e: java.util.concurrent.ExecutionException) {
                throw e.cause ?: e
            }
            emit(nextEmit++, cleaned)
            report(kind)
        }
        try {
            for (index in starts.indices) {
                check(!cancel.get()) { "cancelled" }
                val (window, valid) = load(index)
                val kind = kinds?.get(index) ?: classify(window, valid)
                val future: Future<FloatArray> = if (kind != WindowKind.MODEL) {
                    java.util.concurrent.CompletableFuture.completedFuture(
                        processWindow(primaryLane, window, kind))
                } else {
                    pool.submit(Callable {
                        check(!cancel.get()) { "cancelled" }
                        processWindow(laneForPoolThread(), window, kind)
                    })
                }
                queue.addLast(kind to future)
                if (queue.size >= MAX_IN_FLIGHT) emitOldest()
            }
            while (queue.isNotEmpty()) {
                check(!cancel.get()) { "cancelled" }
                emitOldest()
            }
        } finally {
            // Never return (and let close() run) while a lane might still be inside
            // session.run: cancel the queued work, then wait out the current window.
            queue.forEach { it.second.cancel(true) }
            pool.shutdownNow()
            pool.awaitTermination(10, TimeUnit.MINUTES)
        }
    }

    /**
     * Cleans [samples] of any length in memory (preview segments). Short audio is tiled to one
     * window instead of zero-padded, so the model sees real signal at the edges.
     */
    fun clean(samples: FloatArray, cancel: AtomicBoolean = AtomicBoolean(false),
              progress: (Float) -> Unit = {},
              onProgress: ((Progress) -> Unit)? = null): FloatArray {
        if (samples.isEmpty()) return samples
        resetStats(); val statsStart = System.nanoTime()
        val starts = windowStarts(samples.size)
        val out = FloatArray(samples.size)
        val weights = FloatArray(samples.size)
        runWindows(starts, null, cancel, progress, onProgress,
            load = { index ->
                val start = starts[index]
                val window = FloatArray(MossFormerDsp.MODEL_SAMPLES) { i ->
                    // Reflect past the end instead of zero-padding into the model.
                    val idx = start + i
                    samples[if (idx < samples.size) idx else maxOf(0, 2 * samples.size - 2 - idx)]
                }
                window to minOf(window.size, samples.size - start)
            },
            emit = { index, cleaned ->
                val start = starts[index]
                for (i in cleaned.indices) {
                    val idx = start + i
                    if (idx >= samples.size) break
                    val w = windowWeight(i, index == 0, index == starts.lastIndex)
                    out[idx] += cleaned[i] * w
                    weights[idx] += w
                }
            })
        for (i in out.indices) if (weights[i] > 0f) out[i] /= weights[i]
        finishStats(statsStart)
        return out
    }

    /**
     * Streaming version for whole recordings: reads the raw voice WAV, writes the cleaned WAV,
     * holding only a few windows plus the overlap in memory. Returns samples written.
     * Pass an exact [plan] from [scanPlan] to reuse its classification and to get
     * model-window counts/ETA in [onProgress]; without one, windows are classified as
     * they load and no ETA is reported.
     */
    fun cleanFile(rawWav: File, outWav: File, cancel: AtomicBoolean,
                  plan: Plan? = null,
                  progress: (Float) -> Unit = {},
                  onProgress: ((Progress) -> Unit)? = null): Long {
        resetStats(); val statsStart = System.nanoTime()
        val total = WavFiles.samples(rawWav)
        require(total > 0) { MossCleanService.ERR_EMPTY_VOICE_TRACK }
        val starts = windowStarts(total.toInt())
        val kinds = plan?.kinds?.takeIf { it.size == starts.size }
        var written = 0L
        // Overlap accumulator for the region shared with the next window.
        var tail = FloatArray(0)
        var tailWeights = FloatArray(0)
        RandomAccessFile(rawWav, "r").use { input ->
            WavWriter(outWav, MossFormerDsp.RATE).use { writer ->
                runWindows(starts, kinds, cancel, progress, onProgress,
                    load = { index ->
                        val start = starts[index]
                        val valid = minOf(MossFormerDsp.MODEL_SAMPLES.toLong(), total - start).toInt()
                        readWindow(input, start, total) to valid
                    },
                    emit = { index, cleaned ->
                        val start = starts[index]
                        val valid = minOf(MossFormerDsp.MODEL_SAMPLES.toLong(), total - start).toInt()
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
                        } else {
                            tail = FloatArray(0); tailWeights = FloatArray(0)
                        }
                    })
            }
        }
        check(written == total) { "wrote $written of $total" }
        finishStats(statsStart)
        return written
    }

    override fun close() {
        synchronized(sessions) {
            sessions.forEach { runCatching { it.close() } }
            sessions.clear()
        }
    }

    companion object {
        const val INPUT_NAME = "fbanks"
        /** Gain for skipped silent/noise-only windows (-26 dB), below the live gate floor. */
        const val SILENT_GAIN = 0.05f
        /** Windows loaded/buffered ahead of the lanes at most (bounds memory). */
        const val MAX_IN_FLIGHT = 4

        // Noise-only skip thresholds (see classify). Deliberately conservative: the
        // final level chain's silence gate only opens at -50 dBFS frame RMS, so a
        // stationary window peaking at -45 dBFS block RMS would be gated there anyway
        // even if the model had cleaned it.
        private const val NOISE_MAX_BLOCK_RMS_DB = -45f
        private const val NOISE_MAX_PEAK_DB = -33f
        private const val NOISE_MAX_SPREAD_DB = 5f
        private const val NOISE_MAX_ABOVE_MEDIAN_DB = 8f

        /**
         * Classifies one window from its valid part (reflected padding past [valid] is
         * ignored), in 10 ms blocks with DC removed per block:
         * - SILENT: AC peak <= -50 dBFS and loudest block RMS <= -58 dBFS (near silence;
         *   quiet speech is never skipped).
         * - NOISE_ONLY: at least 1 s valid, loudest block RMS <= -45 dBFS, peak
         *   <= -33 dBFS, and the block levels are stationary (p90-p10 <= 5 dB, loudest
         *   block <= median + 8 dB). Fan/hiss in a pause looks exactly like this;
         *   speech modulates far more and has higher crest, so even quiet speech
         *   normally fails stationarity and still goes to the model. Residual risk: a
         *   sustained, very quiet, flat sound (hum/whisper at <= -45 dBFS under steady
         *   noise) is gated instead of cleaned — the post-cleanup silence gate would
         *   mostly close on it anyway.
         * - MODEL: everything else.
         * Loud windows exit on the first block that rules out both skips.
         */
        fun classify(samples: FloatArray, valid: Int = samples.size): WindowKind {
            val n = valid.coerceIn(0, samples.size)
            if (n == 0) return WindowKind.SILENT
            val block = MossFormerDsp.RATE / 100
            val blockDb = FloatArray((n + block - 1) / block)
            var blocks = 0
            var maxPeakDb = -Float.MAX_VALUE
            var maxRmsDb = -Float.MAX_VALUE
            var i = 0
            while (i < n) {
                val end = minOf(n, i + block)
                var mean = 0.0; var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
                for (j in i until end) { mean += samples[j]; if (samples[j] < lo) lo = samples[j]; if (samples[j] > hi) hi = samples[j] }
                mean /= (end - i)
                val peak = maxOf(hi - mean.toFloat(), mean.toFloat() - lo)
                val peakDb = AudioMath.db(peak)
                var sum = 0.0
                for (j in i until end) { val d = samples[j] - mean; sum += d * d }
                val rmsDb = AudioMath.db(kotlin.math.sqrt(sum / (end - i)).toFloat())
                // One loud/transient block rules out both skips: possible speech.
                if (rmsDb > NOISE_MAX_BLOCK_RMS_DB || peakDb > NOISE_MAX_PEAK_DB) {
                    return WindowKind.MODEL
                }
                if (peakDb > maxPeakDb) maxPeakDb = peakDb
                if (rmsDb > maxRmsDb) maxRmsDb = rmsDb
                blockDb[blocks++] = rmsDb
                i = end
            }
            if (maxPeakDb <= -50f && maxRmsDb <= -58f) return WindowKind.SILENT
            if (n < MossFormerDsp.RATE) return WindowKind.MODEL
            val sorted = blockDb.copyOf(blocks).also { it.sort() }
            fun percentile(p: Float): Float =
                sorted[((blocks - 1) * p).roundToInt().coerceIn(0, blocks - 1)]
            val stationary = percentile(0.9f) - percentile(0.1f) <= NOISE_MAX_SPREAD_DB &&
                maxRmsDb - percentile(0.5f) <= NOISE_MAX_ABOVE_MEDIAN_DB
            return if (stationary) WindowKind.NOISE_ONLY else WindowKind.MODEL
        }

        /** True only when the valid part is near silence (see [classify]). */
        fun isSilentWindow(samples: FloatArray, valid: Int = samples.size): Boolean =
            classify(samples, valid) == WindowKind.SILENT

        /**
         * Classifies the windows of a voice WAV without running the model, for a time
         * estimate and to reuse in [cleanFile]. Exact by default (reads the whole file
         * once, ~1.14x its size with overlap — cheap next to inference); with
         * [sampleLimit] > 0 only that many evenly spaced windows are read and the
         * counts scaled, which is what the UI uses before the user commits.
         */
        fun scanPlan(rawWav: File, sampleLimit: Int = 0): Plan {
            val total = WavFiles.samples(rawWav)
            if (total <= 0) return Plan(0, 0, 0, sampled = false, kinds = emptyList())
            val starts = windowStarts(total.toInt())
            val sampled = sampleLimit > 0 && starts.size > sampleLimit
            val indices = if (!sampled) starts.indices.toList() else {
                val stride = starts.size.toDouble() / sampleLimit
                (0 until sampleLimit).map { (it * stride).toInt() }.distinct()
            }
            var silent = 0; var noiseOnly = 0
            val kinds = if (sampled) null else MutableList(starts.size) { WindowKind.MODEL }
            RandomAccessFile(rawWav, "r").use { input ->
                for (index in indices) {
                    val start = starts[index]
                    val valid = minOf(MossFormerDsp.MODEL_SAMPLES.toLong(), total - start).toInt()
                    val kind = classify(readWindow(input, start, total), valid)
                    when (kind) {
                        WindowKind.SILENT -> silent++
                        WindowKind.NOISE_ONLY -> noiseOnly++
                        WindowKind.MODEL -> Unit
                    }
                    kinds?.set(index, kind)
                }
            }
            if (!sampled) return Plan(starts.size, silent, noiseOnly, sampled = false, kinds = kinds)
            val scale = starts.size.toDouble() / indices.size
            val scaledSilent = (silent * scale).roundToInt().coerceAtMost(starts.size)
            val scaledNoise = (noiseOnly * scale).roundToInt()
                .coerceAtMost(starts.size - scaledSilent)
            return Plan(starts.size, scaledSilent, scaledNoise, sampled = true)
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

        /** Window hop: 3.5 s, leaving a 0.5 s crossfade overlap (see class doc). */
        const val STEP = 7 * MossFormerDsp.RATE / 2
        const val OVERLAP = MossFormerDsp.MODEL_SAMPLES - STEP

        /**
         * Window starts covering [samples], always STEP apart so the overlap is exactly
         * 0.5 s. The last window may run past the end; callers tile real signal into
         * the padding and only keep the valid part.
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
