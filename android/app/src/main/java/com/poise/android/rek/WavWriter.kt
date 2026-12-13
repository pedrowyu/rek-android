package com.poise.android.rek

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

class WavWriter(file: File, private val rate: Int) : AutoCloseable {
    private val out = RandomAccessFile(file, "rw")
    private var bytes = 0L
    private var closed = false
    init { out.setLength(0); out.write(ByteArray(44)) }
    fun write(frame: FloatArray) {
        check(!closed)
        val data = ByteBuffer.allocate(frame.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        frame.forEach { data.putShort((it.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()) }
        out.write(data.array()); bytes += data.capacity()
    }
    override fun close() {
        if (closed) return
        closed = true
        try {
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray(Charsets.US_ASCII)); h.putInt((36 + bytes).toInt())
            h.put("WAVEfmt ".toByteArray(Charsets.US_ASCII)); h.putInt(16)
            h.putShort(1.toShort()); h.putShort(1.toShort()); h.putInt(rate); h.putInt(rate * 2)
            h.putShort(2.toShort()); h.putShort(16.toShort())
            h.put("data".toByteArray(Charsets.US_ASCII)); h.putInt(bytes.toInt())
            out.seek(0); out.write(h.array())
        } finally { out.close() }
    }
}
