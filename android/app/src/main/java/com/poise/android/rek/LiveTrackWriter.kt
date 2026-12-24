package com.poise.android.rek

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/** No disk I/O on the capture thread. WAVs contain the same input blocks used by
 * the mix, before faders but after DSP. Respect source and master mute. A slow
 * disk aborts the stems rather than block the broadcast or silently drop audio. */
internal class LiveTrackWriter(root: File,id: Long,private val hasVoice: Boolean,
    private val gameChannels: Int,private val hasCall: Boolean,private val onFailure: () -> Unit) {
    private data class Block(val voice: ByteArray?,val game: ByteArray?,val call: ByteArray?)
    private val queue = ArrayBlockingQueue<Block>(64)
    private val closing = AtomicBoolean(false)
    private val failed = AtomicBoolean(false)
    private val folder = File(root,id.toString())
    @Volatile private var saved = false
    private val worker: Thread

    init {
        require(gameChannels in 0..2 && (hasVoice || gameChannels > 0 || hasCall))
        check(folder.mkdirs())
        worker = Thread({ run() },"REK isolated WAV").also { it.start() }
    }
    private fun fail() {
        if (failed.compareAndSet(false,true)) onFailure()
        closing.set(true)
    }
    private fun pcm(samples: FloatArray?,frames: Int,mute: Boolean): ByteArray {
        val out = ByteArray(frames*2)
        if (!mute) for (i in 0 until frames) {
            val v = samples?.getOrNull(i)?.takeIf { it.isFinite() } ?: 0f
            val x = (v.coerceIn(-1f,1f)*32767f).roundToInt()
            out[i*2] = x.toByte(); out[i*2+1] = (x shr 8).toByte()
        }
        return out
    }
    @Synchronized private fun submit(block: Block) {
        if (!closing.get() && !failed.get() && !queue.offer(block)) fail()
    }
    fun offerMic(voice: FloatArray,frames: Int,voiceMute: Boolean) {
        if (!closing.get() && frames in 1..16384) submit(Block(pcm(voice,frames,voiceMute),null,null))
    }
    fun offerPlayback(voice: FloatArray?,game: ByteArray,voiceMute: Boolean,gameMute: Boolean) {
        if (closing.get()) return
        val frames = game.size/4
        if (frames !in 1..16384) { fail(); return }
        submit(Block(if (hasVoice) pcm(voice,frames,voiceMute) else null,
            if (gameMute) ByteArray(frames*4) else game.copyOf(frames*4),null))
    }
    fun offerShell(voice: FloatArray?,game: FloatArray?,call: FloatArray?,voiceMute: Boolean,gameMute: Boolean,callMute: Boolean) {
        if (closing.get()) return
        submit(Block(if (hasVoice) pcm(voice,480,voiceMute) else null,
            if (gameChannels > 0) pcm(game,480,gameMute) else null,
            if (hasCall) pcm(call,480,callMute) else null))
    }
    private fun run() {
        val files = ArrayList<Track>()
        var frames = 0
        try {
            val voice = if (hasVoice) Track(File(folder,"voice.wav"),1).also { files.add(it) } else null
            val game = if (gameChannels > 0) Track(File(folder,if (hasCall) "game.wav" else "device.wav"),gameChannels).also { files.add(it) } else null
            val call = if (hasCall) Track(File(folder,"call.wav"),1).also { files.add(it) } else null
            while (!failed.get()) {
                if (closing.get() && queue.isEmpty()) break
                val block = queue.poll(100,TimeUnit.MILLISECONDS) ?: continue
                if (voice != null) voice.write(checkNotNull(block.voice))
                if (game != null) game.write(checkNotNull(block.game))
                if (call != null) call.write(checkNotNull(block.call))
                frames++
            }
            files.forEach { it.close() }
            if (!failed.get() && frames > 0) {
                check(File(folder,"complete").createNewFile())
                saved = true
            }
        } catch (_: Exception) { fail() }
        finally {
            files.forEach { runCatching { it.close() } }
            if (!saved || failed.get()) { saved = false; folder.deleteRecursively() }
            queue.clear()
        }
    }
    fun finish(): Boolean {
        synchronized(this) { closing.set(true) }
        try { worker.join(2500) } catch (_: InterruptedException) { fail() }
        if (worker.isAlive) fail()
        return saved && !failed.get()
    }

    private class Track(file: File,private val channels: Int): AutoCloseable {
        private val out = RandomAccessFile(file,"rw")
        private var length = 0L
        private var closed = false
        init { out.setLength(0); out.write(ByteArray(44)) }
        fun write(data: ByteArray) {
            require(data.size % (channels*2) == 0)
            // 1 GiB per track: bounded disk use, within RIFF limits.
            require(length+data.size <= 1024L*1024*1024)
            out.write(data); length += data.size
        }
        override fun close() {
            if (closed) return
            closed = true
            try {
                val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                h.put("RIFF".toByteArray(Charsets.US_ASCII)); h.putInt((36+length).toInt())
                h.put("WAVEfmt ".toByteArray(Charsets.US_ASCII)); h.putInt(16)
                h.putShort(1.toShort()); h.putShort(channels.toShort()); h.putInt(48000)
                h.putInt(48000*channels*2); h.putShort((channels*2).toShort()); h.putShort(16.toShort())
                h.put("data".toByteArray(Charsets.US_ASCII)); h.putInt(length.toInt())
                out.seek(0); out.write(h.array())
            } finally { out.close() }
        }
    }
}
