package com.poise.android.rek

import android.content.Context
import android.os.SystemClock
import com.poise.android.audio.DF3Processor
import com.poise.android.audio.Denoiser
import com.poise.android.audio.GTCRNProcessor
import com.poise.android.audio.Upsampler
import java.util.concurrent.atomic.AtomicBoolean

/** Reuse existing recording DSP; output is 48 kHz. */
internal class LiveVoiceProcessor(context: Context, model: String, gainDb: Float, automatic: Boolean,
    intensity: String, denoiseIntensity: Float) : AutoCloseable {
    private val denoiser: Denoiser? = when (model) {
        "DF3" -> DF3Processor(context)
        "GTCRN" -> GTCRNProcessor(context)
        else -> null
    }
    val sampleRate = denoiser?.sampleRate ?: 48000
    val frameSize = denoiser?.frameSize ?: 480
    private val factor = 48000 / sampleRate
    val directSamples = frameSize * factor
    private val precision = PrecisionNoiseGate(sampleRate, GateIntensity.from(intensity))
    private val gain = MicGain(gainDb, automatic, sampleRate)
    private val gate = denoiser?.let { SilenceGate(sampleRate) }
    private val up = if (factor == 3) Upsampler() else null
    private var closed = false

    init {
        require(factor == 1 || factor == 3)
        denoiser?.silenceThresholdDb = -50f
        denoiser?.residualGain = (100f - denoiseIntensity.coerceIn(0f, 100f)) / 100f
    }

    @Synchronized fun process(frame: FloatArray): FloatArray {
        if (closed) return FloatArray(directSamples)
        val filtered = denoiser?.processFrame(frame) ?: frame
        val out = gain.process(precision.process(filtered), gate?.update(frame))
        return up?.let { u -> FloatArray(out.size * factor).also { u.process(out, it) } } ?: out
    }

    /** Fixed-size mono 48-kHz input; GTCRN uses a preliminary averaging decimator. */
    @Synchronized fun direct(pcm: ByteArray): FloatArray {
        val frame = FloatArray(frameSize) { i ->
            var sum = 0f
            repeat(factor) { j ->
                val pos = (i * factor + j) * 2
                if (pos + 1 < pcm.size) sum += LiveAudioMix.pcmAt(pcm, pos)
            }
            sum / factor
        }
        return process(frame)
    }

    @Synchronized override fun close() {
        if (!closed) { closed = true; denoiser?.close() }
    }
}

/** Independent microphone with bounded FIFO. Never changes call routing. */
internal class LiveVoiceInput(private val processor: LiveVoiceProcessor, private val source: String,
    private val ring: LiveVoiceRing, private val preferred: android.media.AudioDeviceInfo? = null, private val report: (String?) -> Unit) {
    private val running = AtomicBoolean(false)
    private var worker: Thread? = null

    fun start() {
        val mic = MicCapture(processor.sampleRate, processor.frameSize, echoReduce = false, noFx = false)
        try {
            mic.open(source, preferred)
            running.set(true)
            worker = Thread({
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
                    val frame = FloatArray(processor.frameSize)
                    var pos = 0
                    var lastCheck = 0L
                    var silenced = false
                    while (running.get()) {
                        val n = mic.read(frame, pos, frame.size - pos)
                        if (n < 0) { report("unavailable"); break }
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastCheck >= 500) {
                            lastCheck = now
                            silenced = mic.silenced() == true
                            report(if (silenced) "silenced" else null)
                            if (silenced) ring.clear()
                        }
                        if (n == 0) { Thread.sleep(3); continue }
                        pos += n
                        if (pos == frame.size) {
                            if (silenced) frame.fill(0f)
                            val output = processor.process(frame)
                            if (running.get()) ring.offer(if (silenced) FloatArray(output.size) else output)
                            pos = 0
                        }
                    }
                } catch (_: InterruptedException) {
                    // Normal cancellation.
                } catch (_: Exception) { report("unavailable") }
                catch (_: LinkageError) { report("unavailable") }
                finally {
                    running.set(false); ring.clear(); mic.shutdown(); processor.close()
                }
            }, "REK live voice").also { it.start() }
        } catch (e: Exception) {
            running.set(false); mic.shutdown(); processor.close(); throw e
        }
    }

    fun stop() {
        running.set(false)
        worker?.interrupt()
        runCatching { worker?.join(700) }
        ring.clear()
        if (worker == null) processor.close()
    }
}
