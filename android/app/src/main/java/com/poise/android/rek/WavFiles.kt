package com.poise.android.rek

import com.poise.android.audio.Denoiser
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Helpers for 16-bit mono WAV files written by the shell service and processed after recording. */
object WavFiles {
    /** Creates [file] holding only a 44-byte header placeholder; PCM is appended after it. */
    fun placeholder(file: File) { file.outputStream().use { it.write(ByteArray(44)) } }

    /** Writes a valid header for the PCM already appended to [file]. */
    fun patch(file: File, rate: Int) {
        RandomAccessFile(file, "rw").use { out ->
            val bytes = (out.length() - 44).coerceAtLeast(0)
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray(Charsets.US_ASCII)); h.putInt((36 + bytes).toInt())
            h.put("WAVEfmt ".toByteArray(Charsets.US_ASCII)); h.putInt(16)
            h.putShort(1); h.putShort(1); h.putInt(rate); h.putInt(rate * 2)
            h.putShort(2); h.putShort(16)
            h.put("data".toByteArray(Charsets.US_ASCII)); h.putInt(bytes.toInt())
            out.seek(0); out.write(h.array())
        }
    }

    fun samples(file: File?): Long = if (file == null || !file.exists()) 0 else ((file.length() - 44) / 2).coerceAtLeast(0)

    /** Fraction of 10 ms blocks that contain any non-zero sample (silenced captures are exact zeros). */
    fun liveRatio(file: File?, rate: Int): Double {
        if (file == null || samples(file) == 0L) return 0.0
        val block = (rate / 100).coerceAtLeast(1)
        var blocks = 0L; var live = 0L
        BufferedInputStream(FileInputStream(file), 1 shl 16).use { input ->
            input.skip(44)
            val buf = ByteArray(block * 2)
            while (true) {
                var read = 0
                while (read < buf.size) { val n = input.read(buf, read, buf.size - read); if (n < 0) break; read += n }
                if (read < 2) break
                blocks++
                var any = false
                var i = 0
                while (i + 1 < read) { if (buf[i].toInt() != 0 || buf[i + 1].toInt() != 0) { any = true; break }; i += 2 }
                if (any) live++
                if (read < buf.size) break
            }
        }
        return if (blocks == 0L) 0.0 else live.toDouble() / blocks
    }

    /** Runs the recording-only voice chain (optional AI denoiser, gain, limiter) over a raw WAV. */
    fun processVoice(raw: File, target: File, rate: Int, frameSize: Int, denoiser: Denoiser?, gainDb: Float, agc: Boolean,
                     postGate: Boolean = false, gateIntensity: GateIntensity = GateIntensity.STANDARD) {
        // beta5: MossFormer2 output gets the silence gate too (postGate). Without it the
        // AGC lifted Moss residual hiss in every pause — Pedro's chiado after cleanup.
        val gain = MicGain(gainDb, agc, rate, gateFloorDb = if (postGate) -28f else -24f)
        val gate = if (denoiser != null || postGate) SilenceGate(rate) else null
        // beta6: precision spectral gate after the model (or after Moss), before gain/AGC
        val precision = PrecisionNoiseGate(rate, gateIntensity)
        WavWriter(target, rate).use { writer ->
            BufferedInputStream(FileInputStream(raw), 1 shl 16).use { input ->
                input.skip(44)
                val bytes = ByteArray(frameSize * 2)
                val frame = FloatArray(frameSize)
                val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                while (true) {
                    var read = 0
                    while (read < bytes.size) { val n = input.read(bytes, read, bytes.size - read); if (n < 0) break; read += n }
                    if (read <= 0) break
                    val n = read / 2
                    bb.rewind()
                    for (i in 0 until frameSize) frame[i] = if (i < n) bb.getShort(i * 2) / 32768f else 0f
                    val filtered = denoiser?.processFrame(frame) ?: frame
                    val out = gain.process(precision.process(filtered), gate?.update(frame))
                    writer.write(if (n == frameSize) out else out.copyOf(n))
                    if (read < bytes.size) break
                }
            }
        }
    }

    data class MergeResult(val start: Long, val lagSamples: Int, val gainDb: Float, val filledBlocks: Long,
                           val totalBlocks: Long, val switches: Int)

    /**
     * Lag L (in samples) such that b(t + L) best matches a(t), from cross-correlating 0.25 ms
     * amplitude envelopes. Pure function, unit tested.
     */
    fun estimateLag(a: FloatArray, b: FloatArray, maxLag: Int, hop: Int = 12): Int {
        fun env(x: FloatArray): FloatArray {
            val e = FloatArray(x.size / hop)
            for (i in e.indices) { var s = 0f; for (k in 0 until hop) s += kotlin.math.abs(x[i * hop + k]); e[i] = s / hop }
            val mean = if (e.isEmpty()) 0f else e.average().toFloat()
            for (i in e.indices) e[i] -= mean
            return e
        }
        val ea = env(a); val eb = env(b)
        val m = maxLag / hop
        var best = 0; var bestScore = Double.NEGATIVE_INFINITY
        for (l in -m..m) {
            var sum = 0.0
            for (i in ea.indices) { val j = i + l; if (j in eb.indices) sum += ea[i] * eb[j] }
            if (sum > bestScore) { bestScore = sum; best = l }
        }
        return best * hop
    }

    /**
     * Stitches two mic captures of the same voice. Per 10 ms block the primary (Shizuku) block is
     * used unless it is exact silence; then the secondary (app) block fills the gap. Beta 13 did this
     * without alignment, so during calls (when Android keeps cutting one capture) it kept jumping
     * between two copies a few milliseconds apart and at different levels, which sounded robotic.
     * Now the secondary is time-aligned (envelope cross-correlation) and level-matched, and every
     * switch uses a 2.5 ms crossfade. Offsets are in samples on the video timeline.
     */
    fun mergeBest(primary: File, primaryOffset: Long, secondary: File?, secondaryOffset: Long, target: File, rate: Int): MergeResult {
        val a = Mp4Audio.Pcm(primary, primaryOffset, 0)
        val b = secondary?.let { Mp4Audio.Pcm(it, secondaryOffset, 0) }
        try {
            val block = (rate / 100).coerceAtLeast(1)
            val start = if (b == null) primaryOffset else minOf(primaryOffset, secondaryOffset)
            val end = maxOf(a.end, b?.end ?: 0)
            var lag = 0
            var gain = 1f
            if (b != null) {
                // Find 2 s where both captures carry real audio to measure lag and level.
                val from = maxOf(primaryOffset, secondaryOffset); val to = minOf(a.end, b.end)
                val window = block * 200
                var run = 0; var t = from; var found = -1L
                while (t + block <= to && found < 0) {
                    var ea = 0.0; var eb = 0.0
                    for (i in 0 until block) { val x = a.at(t + i); val y = b.at(t + i); ea += x.toDouble() * x; eb += y.toDouble() * y }
                    val live = ea / block > 100.0 * 100.0 && eb / block > 100.0 * 100.0 // > about -50 dBFS
                    run = if (live) run + 1 else 0
                    if (run * block >= window) found = t + block - window
                    t += block
                }
                if (found >= 0) {
                    val wa = FloatArray(window) { a.at(found + it) / 32768f }
                    val wb = FloatArray(window) { b.at(found + it) / 32768f }
                    lag = estimateLag(wa, wb, rate * 150 / 1000)
                    var ra = 0.0; var rb = 0.0
                    for (i in 0 until window) { val x = wa[i]; val y = b.at(found + i + lag) / 32768f; ra += x * x; rb += y * y }
                    if (rb > 0) gain = kotlin.math.sqrt(ra / rb).toFloat().coerceIn(0.25f, 4f)
                }
            }
            val fade = (rate / 400).coerceAtLeast(1)
            val pa = IntArray(block); val pb = FloatArray(block)
            val out = FloatArray(block)
            var filled = 0L; var total = 0L; var switches = 0
            var previousFromB = false
            WavWriter(target, rate).use { w ->
                var t = start
                fun primaryLive(at: Long, n: Int): Boolean { for (i in 0 until n) if (a.at(at + i) != 0) return true; return false }
                while (t < end) {
                    val n = minOf(block.toLong(), end - t).toInt()
                    var live = false
                    for (i in 0 until n) { pa[i] = a.at(t + i); if (pa[i] != 0) live = true }
                    val fromB = !live && b != null
                    if (fromB) {
                        val nextLive = t + n < end && primaryLive(t + n, minOf(block.toLong(), end - t - n).toInt())
                        for (i in 0 until n) {
                            var v = b!!.at(t + i + lag) * gain / 32768f
                            if (!previousFromB && i < fade) v *= i.toFloat() / fade
                            if (nextLive && i >= n - fade) v *= (n - 1 - i).toFloat() / fade
                            pb[i] = v.coerceIn(-1f, 1f)
                        }
                        filled++
                    }
                    if (fromB != previousFromB && total > 0) switches++
                    for (i in 0 until n) out[i] = if (fromB) pb[i] else pa[i] / 32768f
                    w.write(if (n == block) out else out.copyOf(n))
                    previousFromB = fromB; total++; t += n
                }
            }
            return MergeResult(start, lag, AudioMath.db(gain), filled, total, switches)
        } finally { a.close(); b?.close() }
    }
}
