package com.poise.android.rek

import android.media.*
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.abs

/** Encodes the recorded PCM to AAC and interleaves it with the existing H264 track.
 * Timing uses monotonic start offsets and model delay; drift is not yet corrected. */
object Mp4Audio {
    private class Pcm(file: File, private val offset: Long, private val trim: Long) : AutoCloseable {
        private val input = RandomAccessFile(file, "r")
        val end = offset + ((input.length() - 44) / 2 - trim).coerceAtLeast(0)
        private var cursor = 0L
        init { input.seek(44 + trim * 2) }
        fun at(index: Long): Int {
            if (index < offset || index >= end) return 0
            val target = index - offset
            if (cursor != target) input.seek(44 + (trim + target) * 2)
            cursor = target + 1
            val lo = input.read(); val hi = input.read()
            return if (lo < 0 || hi < 0) 0 else ((hi shl 8) or lo).toShort().toInt()
        }
        override fun close() = input.close()
    }
    fun join(video: File, mic: File?, internal: File?, rate: Int, micOffsetUs: Long,
             delaySamples: Int, internalOffsetUs: Long, target: File, voiceMix: Float = 1f, gameMix: Float = 0.65f) {
        val audio = File(target.parentFile, target.name + ".aac.m4a")
        try {
            require(mic != null || internal != null)
            val voice = mic?.let { Pcm(it, micOffsetUs * rate / 1_000_000L, delaySamples.toLong()) }
            try {
                val game = internal?.let { Pcm(it, internalOffsetUs * rate / 1_000_000L, 0) }
                try { encode(voice, game, rate, audio, voiceMix, gameMix) } finally { game?.close() }
            } finally { voice?.close() }
            mux(video, audio, target)
        } finally { audio.delete() }
    }
    private fun encode(voice: Pcm?, game: Pcm?, rate: Int, file: File, voiceMix: Float, gameMix: Float) {
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        var writer: MediaMuxer? = null
        var started = false
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1)
            format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            format.setInteger(MediaFormat.KEY_BIT_RATE, 96000)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val out = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            writer = out
            val info = MediaCodec.BufferInfo()
            val end = maxOf(voice?.end ?: 0, game?.end ?: 0)
            var position = 0L
            var sentEos = false
            var receivedEos = false
            var lastProgress = android.os.SystemClock.elapsedRealtime()
            var track = -1
            while (!receivedEos) {
                check(android.os.SystemClock.elapsedRealtime() - lastProgress < 15000) { "AAC encoder stalled" }
                if (!sentEos) {
                    val i = codec.dequeueInputBuffer(10000)
                    if (i >= 0) {
                        val b = checkNotNull(codec.getInputBuffer(i))
                        b.clear(); b.order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        val n = minOf(b.remaining() / 2L, end - position).coerceAtLeast(0).toInt()
                        for (j in 0 until n) {
                            val v = voice?.at(position + j) ?: 0
                            val g = game?.at(position + j) ?: 0
                            b.putShort(MixMath.sample(v, g, voiceMix, gameMix))
                        }
                        val pts = position * 1_000_000L / rate
                        codec.queueInputBuffer(i, 0, n * 2, pts, if (n == 0) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        position += n; sentEos = n == 0
                        lastProgress = android.os.SystemClock.elapsedRealtime()
                    }
                }
                when (val i = codec.dequeueOutputBuffer(info, 10000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = out.addTrack(codec.outputFormat); out.start(); started = true
                        lastProgress = android.os.SystemClock.elapsedRealtime()
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (i >= 0) {
                        val b = checkNotNull(codec.getOutputBuffer(i))
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            check(started); b.position(info.offset); b.limit(info.offset + info.size)
                            out.writeSampleData(track, b, info)
                        }
                        receivedEos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        codec.releaseOutputBuffer(i, false)
                        lastProgress = android.os.SystemClock.elapsedRealtime()
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }; codec.release()
            try { if (started) writer?.stop() } finally { writer?.release() }
        }
    }
    private fun mux(video: File, audio: File, target: File) {
        val v = MediaExtractor(); val a = MediaExtractor()
        var writer: MediaMuxer? = null
        var started = false
        try {
            v.setDataSource(video.absolutePath); a.setDataSource(audio.absolutePath)
            val vi = (0 until v.trackCount).first { v.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
            val ai = (0 until a.trackCount).first { a.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            val vf = v.getTrackFormat(vi)
            val out = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            writer = out
            val vt = out.addTrack(vf); val at = out.addTrack(a.getTrackFormat(ai))
            v.selectTrack(vi); a.selectTrack(ai); out.start(); started = true
            val b = ByteBuffer.allocateDirect(8 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            val limit = if (vf.containsKey(MediaFormat.KEY_DURATION)) vf.getLong(MediaFormat.KEY_DURATION) else Long.MAX_VALUE
            while (v.sampleTime >= 0 || (a.sampleTime >= 0 && a.sampleTime <= limit)) {
                val useVideo = v.sampleTime >= 0 && (a.sampleTime < 0 || a.sampleTime > limit || v.sampleTime <= a.sampleTime)
                val ex = if (useVideo) v else a
                b.clear()
                val n = ex.readSampleData(b, 0)
                if (n < 0) break
                info.set(0, n, ex.sampleTime, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                out.writeSampleData(if (useVideo) vt else at, b, info)
                ex.advance()
            }
        } finally {
            v.release(); a.release()
            try { if (started) writer?.stop() } finally { writer?.release() }
        }
    }
}
