package com.poise.android.rek

import android.media.*
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.abs

/** Encodes the recorded PCM to AAC and interleaves it with the existing H264 track.
 * Timing uses monotonic start offsets and model delay; drift is not yet corrected. */
object Mp4Audio {
    /** Block-cached 16-bit PCM reader. Beta 04 issued two read() syscalls per sample, which made
     *  finalizing a 10-minute recording take minutes; this reads 64K samples per syscall. */
    internal class Pcm(file: File, private val offset: Long, private val trim: Long) : AutoCloseable {
        private val input = RandomAccessFile(file, "r")
        private val total = ((input.length() - 44) / 2 - trim).coerceAtLeast(0)
        val end = offset + total
        val start get() = offset
        private val bytes = ByteArray(BLOCK * 2)
        private val block = ShortArray(BLOCK)
        private var blockStart = -1L
        private var blockLength = 0
        fun at(index: Long): Int {
            if (index < offset || index >= end) return 0
            val target = index - offset
            if (blockStart < 0 || target < blockStart || target >= blockStart + blockLength) load(target)
            val i = (target - blockStart).toInt()
            return if (i in 0 until blockLength) block[i].toInt() else 0
        }
        private fun load(target: Long) {
            blockStart = target
            input.seek(44 + (trim + target) * 2)
            val wanted = (minOf(BLOCK.toLong(), total - target) * 2).toInt()
            var read = 0
            while (read < wanted) { val n = input.read(bytes, read, wanted - read); if (n < 0) break; read += n }
            blockLength = read / 2
            ByteBuffer.wrap(bytes, 0, blockLength * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(block, 0, blockLength)
        }
        override fun close() = input.close()
        companion object { const val BLOCK = 65536 }
    }
    /** @return voice gain applied by automatic balance in dB, or NaN when it did not run. */
    /**
     * Mixes voice + game/combined (+ separate call, when split) into AAC and muxes it with
     * the screen video.
     * @param internal game/media track when split, combined game+call track when not.
     * @param call call-only track (friends' voices) for split recordings; null when combined.
     *   Ducking (voice priority) lowers [internal] only, never the call.
     * @param targetFd when set, the MP4 is written straight to it (e.g. a MediaStore gallery entry),
     *   avoiding a second full copy of the video (Beta 20).
     * @param levels voice and other active levels measured live; the other is the call when
     *   split, else the game/combined track. When null they are scanned from the files.
     * @param progress 0..1 while encoding and muxing. Pass it by name: the call parameters
     *   sit before it, so a positional lambda no longer binds here.
     * @return voice gain applied by automatic balance in dB, or NaN when it did not run.
     */
    fun join(video: File, mic: File?, internal: File?, rate: Int, micOffsetUs: Long,
             delaySamples: Int, internalOffsetUs: Long, target: File?, voiceMix: Float = 1f, gameMix: Float = 0.65f, master: Float = 1f,
             duckDb: Float = 0f, autoBalance: Boolean = false, targetFd: java.io.FileDescriptor? = null,
             levels: Pair<Float?, Float?>? = null, call: File? = null, callOffsetUs: Long = 0,
             callMix: Float = 0.65f,
             voiceMutes: List<MuteInterval> = emptyList(), gameMutes: List<MuteInterval> = emptyList(),
             callMutes: List<MuteInterval> = emptyList(),
             gameGainAutomation: List<GainPoint> = emptyList(),
             callGainAutomation: List<GainPoint> = emptyList(),
             progress: (Float) -> Unit = {}): Float {
        require(target != null || targetFd != null)
        val audio = File(video.parentFile, video.name + ".aac.m4a")
        var applied = Float.NaN
        try {
            require(mic != null || internal != null || call != null)
            val voice = mic?.let { Pcm(it, micOffsetUs * rate / 1_000_000L, delaySamples.toLong()) }
            try {
                val game = internal?.let { Pcm(it, internalOffsetUs * rate / 1_000_000L, 0) }
                try {
                    val callPcm = call?.let { Pcm(it, callOffsetUs * rate / 1_000_000L, 0) }
                    try {
                        var voiceLevel = voiceMix
                        // Automatic balance compares the voice to the call when there is a
                        // separate call track, else to the game/combined track as before.
                        val other = callPcm ?: game
                        if (autoBalance && voice != null && other != null) {
                            val v = if (levels != null) levels.first else Loudness.activeDb({ voice.at(it) }, voice.start, voice.end, rate)
                            val g = if (levels != null) levels.second else Loudness.activeDb({ other.at(it) }, other.start, other.end, rate)
                            applied = Loudness.balanceGainDb(v, g)
                            voiceLevel = voiceMix * AudioMath.linear(applied)
                        }
                        encode(voice, game, callPcm, rate, audio, voiceLevel, gameMix, callMix, master, duckDb,
                            voiceMutes, gameMutes, callMutes, gameGainAutomation, callGainAutomation) { progress(it * 0.45f) }
                    } finally { callPcm?.close() }
                } finally { game?.close() }
            } finally { voice?.close() }
            mux(video, audio, { if (targetFd != null) MediaMuxer(targetFd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                else MediaMuxer(target!!.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4) }) { progress(0.45f + it * 0.55f) }
            progress(1f)
        } finally { audio.delete() }
        return applied
    }
    private fun encode(voice: Pcm?, game: Pcm?, call: Pcm?, rate: Int, file: File, voiceMix: Float,
                       gameMix: Float, callMix: Float, master: Float, duckDb: Float,
                       voiceMutes: List<MuteInterval> = emptyList(),
                       gameMutes: List<MuteInterval> = emptyList(),
                       callMutes: List<MuteInterval> = emptyList(),
                       gameGainAutomation: List<GainPoint> = emptyList(),
                       callGainAutomation: List<GainPoint> = emptyList(),
                       progress: (Float) -> Unit) {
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
            // Ducking lowers the game/combined track only; a split call track is never ducked.
            val ducker = if (voice != null && game != null && duckDb > 0.1f) Ducker(rate, duckDb) else null
            val end = maxOf(voice?.end ?: 0, game?.end ?: 0, call?.end ?: 0)
            // Mixer mute automation: each channel is silenced exactly inside its muted
            // stretches on the video timeline; outside them the slider level applies.
            val voiceGate = MuteGate(voiceMutes, rate)
            val gameGate = MuteGate(gameMutes, rate)
            val callGate = MuteGate(callMutes, rate)
            // Media-volume automation multiplies the game/combined channel only; a split
            // call channel keeps its own level. Combined mode therefore also follows the
            // phone volume for friends' voices, which the UI warns about.
            val mediaGain = GainGate(gameGainAutomation, rate)
            val callGain = GainGate(callGainAutomation, rate)
            var position = 0L
            var sentEos = false
            var receivedEos = false
            var lastProgress = android.os.SystemClock.elapsedRealtime()
            var track = -1
            var reported = -1
            while (!receivedEos) {
                check(android.os.SystemClock.elapsedRealtime() - lastProgress < 15000) { "AAC encoder stalled" }
                if (!sentEos) {
                    // Beta 19 waited 10 ms here and drained one output per pass, so a 1-hour recording
                    // spent tens of minutes in AAC encoding. Now input never blocks long and all ready
                    // output is drained every pass.
                    val i = codec.dequeueInputBuffer(1000)
                    if (i >= 0) {
                        val b = checkNotNull(codec.getInputBuffer(i))
                        b.clear(); b.order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        val n = minOf(b.remaining() / 2L, end - position).coerceAtLeast(0).toInt()
                        for (j in 0 until n) {
                            val at = position + j
                            val vGain = if (voiceGate.mutedAt(at)) 0f else voiceMix
                            val gGain = if (gameGate.mutedAt(at)) 0f else (gameMix * mediaGain.gainAt(at)).coerceAtMost(1f)
                            val cGain = if (callGate.mutedAt(at)) 0f else (callMix * callGain.gainAt(at)).coerceAtMost(1f)
                            val v = voice?.at(at) ?: 0
                            val g = game?.at(at) ?: 0
                            val c = call?.at(at) ?: 0
                            val duck = ducker?.next(v * vGain / 32768f) ?: 1f
                            b.putShort(MixMath.sample3(v, g, c, vGain, gGain * duck, cGain, master))
                        }
                        val pts = position * 1_000_000L / rate
                        codec.queueInputBuffer(i, 0, n * 2, pts, if (n == 0) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        position += n; sentEos = n == 0
                        lastProgress = android.os.SystemClock.elapsedRealtime()
                        val pct = if (end > 0) (position * 100 / end).toInt() else 100
                        if (pct != reported) { reported = pct; progress(pct / 100f) }
                    }
                }
                drain@ while (true) {
                    when (val i = codec.dequeueOutputBuffer(info, if (sentEos) 10000 else 0)) {
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            track = out.addTrack(codec.outputFormat); out.start(); started = true
                            lastProgress = android.os.SystemClock.elapsedRealtime()
                        }
                        MediaCodec.INFO_TRY_AGAIN_LATER -> break@drain
                        else -> if (i >= 0) {
                            val b = checkNotNull(codec.getOutputBuffer(i))
                            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                check(started); b.position(info.offset); b.limit(info.offset + info.size)
                                out.writeSampleData(track, b, info)
                            }
                            receivedEos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            codec.releaseOutputBuffer(i, false)
                            lastProgress = android.os.SystemClock.elapsedRealtime()
                            if (receivedEos) break@drain
                        }
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }; codec.release()
            try { if (started) writer?.stop() } finally { writer?.release() }
        }
    }
    private fun mux(video: File, audio: File, open: () -> MediaMuxer, progress: (Float) -> Unit) {
        val v = MediaExtractor(); val a = MediaExtractor()
        var writer: MediaMuxer? = null
        var started = false
        try {
            v.setDataSource(video.absolutePath); a.setDataSource(audio.absolutePath)
            val vi = (0 until v.trackCount).first { v.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
            val ai = (0 until a.trackCount).first { a.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            val vf = v.getTrackFormat(vi)
            val out = open()
            writer = out
            val vt = out.addTrack(vf); val at = out.addTrack(a.getTrackFormat(ai))
            v.selectTrack(vi); a.selectTrack(ai); out.start(); started = true
            val b = ByteBuffer.allocateDirect(8 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            val limit = if (vf.containsKey(MediaFormat.KEY_DURATION)) vf.getLong(MediaFormat.KEY_DURATION) else Long.MAX_VALUE
            var reported = -1
            while (v.sampleTime >= 0 || (a.sampleTime >= 0 && a.sampleTime <= limit)) {
                val useVideo = v.sampleTime >= 0 && (a.sampleTime < 0 || a.sampleTime > limit || v.sampleTime <= a.sampleTime)
                val ex = if (useVideo) v else a
                b.clear()
                val n = ex.readSampleData(b, 0)
                if (n < 0) break
                info.set(0, n, ex.sampleTime, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                out.writeSampleData(if (useVideo) vt else at, b, info)
                if (useVideo && limit != Long.MAX_VALUE && limit > 0) {
                    val pct = (ex.sampleTime * 100 / limit).toInt().coerceIn(0, 100)
                    if (pct != reported) { reported = pct; progress(pct / 100f) }
                }
                ex.advance()
            }
        } finally {
            v.release(); a.release()
            try { if (started) writer?.stop() } finally { writer?.release() }
        }
    }
}
