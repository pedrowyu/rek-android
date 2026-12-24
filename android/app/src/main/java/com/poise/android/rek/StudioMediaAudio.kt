package com.poise.android.rek

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.SystemClock
import java.io.File
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Immutable decoded audio. Source video duration is also the loop period for its audio.
 * The audio callback never opens media files, invokes codecs, or waits for the UI.
 * Downmix to mono at decode time to match the REK voice/call paths.
 */
internal data class StudioPcm(val samples: ShortArray, val sampleRate: Int, val loopUs: Long) {
    fun at(us: Long): Float {
        if (samples.isEmpty() || sampleRate <= 0 || loopUs <= 0L) return 0f
        val position = ((us.coerceAtLeast(0L) % loopUs) * sampleRate / 1_000_000L).toInt()
        return (samples.getOrNull(position)?.toInt() ?: 0) / 32768f
    }
}
internal data class StudioAudioTrack(val pcm: StudioPcm, val gain: Float)
internal class StudioAudioBank(private val tracks: List<StudioAudioTrack>, private val startNs: Long) {
    fun samples(count: Int, nowNs: Long = SystemClock.elapsedRealtimeNanos()): FloatArray? {
        if (tracks.isEmpty() || count <= 0) return null
        val endUs = ((nowNs-startNs)/1000L).coerceAtLeast(0)
        // Capture callback delivers the preceding audio block, not a future block.
        val startUs = endUs-count*1_000_000L/48000
        return FloatArray(count) { i ->
            val at = startUs+i*1_000_000L/48000
            if(at<0L) 0f else tracks.fold(0f) { v,t -> v + t.pcm.at(at)*t.gain }
        }
    }
}

internal object StudioAudioDecode {
    // Physical safety budgets, not scene or layer-count caps.
    private const val MAX_SAMPLES = 24_000_000
    private class Builder(private val max: Int) {
        var size=0
        var array=ShortArray(minOf(max,16384))
        fun add(sample: Short) {
            require(size<max) { "Media audio memory budget exceeded" }
            if(size==array.size) array=array.copyOf(minOf(max,maxOf(1,array.size*2)))
            array[size++]=sample
        }
        fun finish()=array.copyOf(size)
    }
    fun prepare(context: Context, scene: StudioScene): List<StudioAudioTrack> {
        val cache=mutableMapOf<String,StudioPcm?>()
        var available=MAX_SAMPLES
        val tracks=mutableListOf<StudioAudioTrack>()
        for(layer in scene.layers) {
            if(Thread.currentThread().isInterrupted) throw InterruptedException()
            if(!layer.visible || layer.source!=StudioSource.MEDIA || layer.mediaKind!=StudioMediaKind.VIDEO || layer.audioMuted || layer.audioGain<=0f) continue
            if(!cache.containsKey(layer.value)) {
                val decoded=decode(StudioProjects.asset(context,layer.value,StudioMediaKind.VIDEO),available)
                available-=decoded?.samples?.size ?: 0
                cache[layer.value]=decoded
            }
            cache[layer.value]?.let { tracks.add(StudioAudioTrack(it,layer.audioGain.coerceIn(0f,1.5f))) }
        }
        return tracks
    }
    private fun decode(file: File, budget: Int): StudioPcm? {
        val extractor=MediaExtractor()
        var codec: MediaCodec?=null
        try {
            extractor.setDataSource(file.absolutePath)
            val index=(0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true } ?: return null
            require(budget>0) { "Media audio memory budget exceeded" }
            val format=extractor.getTrackFormat(index)
            val loopUs=MediaMetadataRetriever().use { reader ->
                reader.setDataSource(file.absolutePath)
                (reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L)*1000L
            }
            require(loopUs>0)
            extractor.selectTrack(index)
            val audioStart=extractor.sampleTime.coerceAtLeast(0)
            val decoder=MediaCodec.createDecoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
            codec=decoder
            decoder.configure(format,null,null,0)
            decoder.start()
            var rate=format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels=format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var encoding=AudioFormat.ENCODING_PCM_16BIT
            val out=Builder(budget)
            val info=MediaCodec.BufferInfo()
            var inputEnd=false
            var outputEnd=false
            var lastProgress=SystemClock.elapsedRealtime()
            var firstOutput=true
            while(!outputEnd) {
                if(Thread.currentThread().isInterrupted) throw InterruptedException()
                if(!inputEnd) {
                    val i=decoder.dequeueInputBuffer(10000)
                    if(i>=0) {
                        val input=checkNotNull(decoder.getInputBuffer(i))
                        input.clear()
                        val n=extractor.readSampleData(input,0)
                        if(n<0) { decoder.queueInputBuffer(i,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputEnd=true }
                        else { decoder.queueInputBuffer(i,0,n,extractor.sampleTime.coerceAtLeast(0),0); extractor.advance() }
                        lastProgress=SystemClock.elapsedRealtime()
                    }
                }
                val i=decoder.dequeueOutputBuffer(info,10000)
                if(i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f=decoder.outputFormat
                    val newRate=f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    require(out.size==0 || newRate==rate)
                    rate=newRate
                    channels=f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    encoding=if(f.containsKey(MediaFormat.KEY_PCM_ENCODING)) f.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                    require(rate in 8000..192000 && channels in 1..8 && encoding in listOf(AudioFormat.ENCODING_PCM_16BIT,AudioFormat.ENCODING_PCM_FLOAT))
                    lastProgress=SystemClock.elapsedRealtime()
                } else if(i>=0) {
                    try {
                        outputEnd=info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if(info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            require(rate in 8000..192000 && channels in 1..8)
                            val buffer=checkNotNull(decoder.getOutputBuffer(i)).duplicate().order(ByteOrder.LITTLE_ENDIAN)
                            buffer.position(info.offset)
                            buffer.limit(info.offset+info.size)
                            if(firstOutput) {
                                firstOutput=false
                                val start=if(info.presentationTimeUs>=0) info.presentationTimeUs else audioStart
                                val silence=(start*rate/1_000_000L).coerceAtMost(budget.toLong()).toInt()
                                repeat(silence) { out.add(0) }
                            }
                            val bytes=if(encoding==AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                            while(buffer.remaining()>=bytes*channels) {
                                var sum=0f
                                repeat(channels) {
                                    sum+=if(bytes==4) buffer.float.let { if(it.isFinite()) it.coerceIn(-1f,1f) else 0f } else buffer.short/32768f
                                }
                                out.add((sum/channels*32768f).roundToInt().coerceIn(-32768,32767).toShort())
                            }
                        }
                    } finally { decoder.releaseOutputBuffer(i,false) }
                    lastProgress=SystemClock.elapsedRealtime()
                }
                check(SystemClock.elapsedRealtime()-lastProgress<5000L) { "Audio decoder stalled" }
            }
            return StudioPcm(out.finish(),rate,loopUs)
        } finally {
            codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
            extractor.release()
        }
    }
}
