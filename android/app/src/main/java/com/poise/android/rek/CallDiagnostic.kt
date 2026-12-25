package com.poise.android.rek

import kotlin.math.pow
import kotlin.math.log10
import java.util.Locale

/** Aggregated technical statistics only; no audio content, identifiers or app names. */
class CallDiagnostic {
    private var inputEnergy = 0.0
    private var outputEnergy = 0.0
    private var samples = 0L
    private var audibleSamples = 0L
    private var checks = 0L
    private var silencedChecks = 0L
    private var unknownChecks = 0L
    private var maxPlayback = -120f
    private val modes = linkedSetOf<Int>()
    private val routes = linkedSetOf<Int>()
    private val notes = mutableListOf<String>()
    private val segments = mutableListOf<String>()
    private var padEvents = 0
    private var padMs = 0L
    /** Aggregates timeline padding instead of one line per event (Beta 06 report was flooded). */
    fun padded(ms: Long) { padEvents++; padMs += ms }
    /** One line per microphone source period: how much audio actually arrived. */
    fun segment(text: String) { if (segments.size < 30) segments.add(text) }
    private var droppedNotes = 0
    /** Technical event (source switches, restarts, padding). Bounded; never audio content. */
    fun note(text: String) { if (notes.size < 40) notes.add(text) else droppedNotes++ }
    fun observe(inputDb: Float, outputDb: Float, n: Int) {
        if (n <= 0) return
        inputEnergy += 10.0.pow(inputDb / 10.0) * n
        outputEnergy += 10.0.pow(outputDb / 10.0) * n
        samples += n
        if (inputDb > -60f) audibleSamples += n
    }
    fun observeSystem(mode: Int, silenced: Boolean?, route: Int?, playbackDb: Float?) {
        modes.add(mode); route?.let { routes.add(it) }
        checks++
        if (silenced == true) silencedChecks++
        if (silenced == null) unknownChecks++
        playbackDb?.let { maxPlayback = maxOf(maxPlayback, it) }
    }
    private fun level(energy: Double) = if (samples == 0L) "n/a" else "%.1f dBFS".format(Locale.US, 10 * log10((energy / samples).coerceAtLeast(1e-12)))
    fun report(device: String, sdk: Int, source: Int, model: String, gain: Float, rate: Int, seconds: Long,
               result: String, playbackSaved: Boolean, micStatus: String): String = buildString {
        appendLine("REK Call diagnostic | format 1.0.0")
        appendLine("Device: $device | API $sdk")
        appendLine("Source: $source | Model requested: $model | Max gain: $gain dB | Rate: $rate")
        appendLine("Duration (s): $seconds | Result: $result | Mic: $micStatus")
        appendLine("Mic RMS input: " + level(inputEnergy))
        appendLine("Mic RMS output: " + level(outputEnergy))
        appendLine("Mic frames above -60 dBFS: " + if (samples == 0L) "n/a" else "%.1f%%".format(Locale.US, 100.0 * audibleSamples / samples))
        appendLine("System silenced checks: $silencedChecks / $checks (unknown: $unknownChecks)")
        appendLine("Audio modes: " + modes.joinToString())
        appendLine("Input device types: " + routes.joinToString())
        appendLine("Playback saved: $playbackSaved | Highest observed frame RMS: $maxPlayback dBFS")
        appendLine("Playback level cannot identify remote call audio. Muted/paused mic frames excluded from RMS.")
        appendLine("Mic padding: $padEvents events, $padMs ms total")
        if (segments.isNotEmpty()) { appendLine("Mic segments (source | device | in call | seconds | frames delivered | non-zero audio | silenced checks):"); segments.forEach { appendLine("- $it") } }
        if (notes.isNotEmpty()) { appendLine("Events:"); notes.forEach { appendLine("- $it") } }
        if (droppedNotes > 0) appendLine("- ($droppedNotes more events omitted)")
    }
}
