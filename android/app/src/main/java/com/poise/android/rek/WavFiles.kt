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
    fun processVoice(raw: File, target: File, rate: Int, frameSize: Int, denoiser: Denoiser?, gainDb: Float, agc: Boolean) {
        val gain = MicGain(gainDb, agc, rate)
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
                    val out = gain.process(filtered)
                    writer.write(if (n == frameSize) out else out.copyOf(n))
                    if (read < bytes.size) break
                }
            }
        }
    }

    /**
     * Stitches two time-aligned mic captures: per 10 ms block, the primary (Shizuku) block is used
     * unless it is exact silence, in which case the secondary (app) block fills the gap. Beta 12
     * recordings had cuts where one capture was silenced by Android during the call.
     * Offsets are in samples on the shared video timeline. Returns the output's start offset.
     */
    fun mergeBest(primary: File, primaryOffset: Long, secondary: File?, secondaryOffset: Long, target: File, rate: Int): Long {
        val a = Mp4Audio.Pcm(primary, primaryOffset, 0)
        val b = secondary?.let { Mp4Audio.Pcm(it, secondaryOffset, 0) }
        try {
            val start = if (b == null) primaryOffset else minOf(primaryOffset, secondaryOffset)
            val end = maxOf(a.end, b?.end ?: 0)
            val block = (rate / 100).coerceAtLeast(1)
            val pa = IntArray(block); val pb = IntArray(block)
            val out = FloatArray(block)
            WavWriter(target, rate).use { w ->
                var t = start
                while (t < end) {
                    val n = minOf(block.toLong(), end - t).toInt()
                    var live = false
                    for (i in 0 until n) { pa[i] = a.at(t + i); if (pa[i] != 0) live = true }
                    if (!live && b != null) for (i in 0 until n) pb[i] = b.at(t + i)
                    for (i in 0 until n) out[i] = (if (live || b == null) pa[i] else pb[i]) / 32768f
                    w.write(if (n == block) out else out.copyOf(n))
                    t += n
                }
            }
            return start
        } finally { a.close(); b?.close() }
    }
}
