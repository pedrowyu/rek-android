package com.poise.android.rek

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties

/**
 * The separate tracks behind one finished recording (Beta 21). The final MP4 in the gallery is a
 * mix; cleaning only the microphone afterwards is possible because REK keeps the raw voice WAV
 * and the internal-audio WAV in filesDir/recordings. New recordings also write a small sidecar
 * (<id>_tracks.properties) with the offsets and mix settings used, so a later cleanup remix
 * matches the original. Recordings from before Beta 21 have no sidecar: their tracks are found
 * by file name and default offsets/settings are used, which the UI states honestly.
 */
data class RecordingTracks(
    val id: Long,
    /** Raw microphone WAV (before DeepFilter/GTCRN): the MossFormer2 input, so denoisers never stack. */
    val rawVoice: File,
    /** Voice WAV as mixed into the original video (live denoiser + gain), for the A/B preview. */
    val treatedVoice: File?,
    /**
     * Game/media WAV when the recording split game and call, or the combined game+call WAV
     * when it did not (the pre-split meaning). Never processed by the cleanup.
     * Null when none was captured.
     */
    val internal: File?,
    /**
     * Call-only WAV (friends' voices, USAGE_VOICE_COMMUNICATION) for split recordings.
     * Null for combined recordings: there is no separate call channel to remix.
     */
    val call: File? = null,
    val rate: Int = 48000,
    val micOffsetUs: Long = 0,
    val internalOffsetUs: Long = 0,
    val callOffsetUs: Long = 0,
    val voiceMix: Float = 1f,
    val gameMix: Float = 0.65f,
    /** Call channel level as mixed (split recordings only). */
    val callMix: Float = 0.65f,
    val masterMix: Float = 1f,
    val duckDb: Float = 0f,
    /** Mixer mute stretches per channel (video timeline, microseconds), Beta 22 fix. */
    val voiceMutes: List<MuteInterval> = emptyList(),
    val gameMutes: List<MuteInterval> = emptyList(),
    val callMutes: List<MuteInterval> = emptyList(),
    /** "Follow phone media volume" gain points for the game/combined channel. */
    val gameGainAutomation: List<GainPoint> = emptyList(),
    val callGainAutomation: List<GainPoint> = emptyList(),
    val autoBalance: Boolean = false,
    val gainDb: Float = 12f,
    val agc: Boolean = true,
    val gateMode: String = "STANDARD",
    /** True when offsets/settings came from the sidecar; false for pre-Beta-21 recordings. */
    val exact: Boolean = false
)

object RecordingTracksStore {
    fun dir(context: Context): File = File(context.filesDir, "recordings").apply { mkdirs() }

    fun write(context: Context, tracks: RecordingTracks) {
        val p = Properties()
        p.setProperty("id", tracks.id.toString())
        p.setProperty("rawVoice", tracks.rawVoice.name)
        tracks.treatedVoice?.let { p.setProperty("treatedVoice", it.name) }
        tracks.internal?.let { p.setProperty("internal", it.name) }
        tracks.call?.let { p.setProperty("call", it.name) }
        p.setProperty("rate", tracks.rate.toString())
        p.setProperty("micOffsetUs", tracks.micOffsetUs.toString())
        p.setProperty("internalOffsetUs", tracks.internalOffsetUs.toString())
        p.setProperty("callOffsetUs", tracks.callOffsetUs.toString())
        p.setProperty("voiceMix", tracks.voiceMix.toString())
        p.setProperty("gameMix", tracks.gameMix.toString())
        p.setProperty("callMix", tracks.callMix.toString())
        p.setProperty("masterMix", tracks.masterMix.toString())
        p.setProperty("duckDb", tracks.duckDb.toString())
        p.setProperty("voiceMutes", MuteAutomation.encode(tracks.voiceMutes))
        p.setProperty("gameMutes", MuteAutomation.encode(tracks.gameMutes))
        p.setProperty("callMutes", MuteAutomation.encode(tracks.callMutes))
        p.setProperty("gameGainAutomation", GainAutomation.encode(tracks.gameGainAutomation))
        p.setProperty("callGainAutomation", GainAutomation.encode(tracks.callGainAutomation))
        p.setProperty("autoBalance", tracks.autoBalance.toString())
        p.setProperty("gainDb", tracks.gainDb.toString())
        p.setProperty("agc", tracks.agc.toString())
        p.setProperty("gateMode", tracks.gateMode)
        runCatching {
            File(dir(context), "${tracks.id}_tracks.properties").outputStream().use { p.store(it, "REK tracks") }
        }
    }

    /** Recording id from a gallery/app file name: REK_20261215_155100.mp4 or 1765..._rek.mp4. */
    fun idFromName(name: String): Long? {
        Regex("^(\\d+)_rek\\.mp4$").find(name)?.let { return it.groupValues[1].toLongOrNull() }
        Regex("^REK_(\\d{8})_(\\d{6})").find(name)?.let { m ->
            val parsed = runCatching {
                SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse("${m.groupValues[1]}_${m.groupValues[2]}")
            }.getOrNull() ?: return null
            return parsed.time
        }
        return null
    }

    /**
     * Finds the tracks for a gallery video, or null when the raw voice track is gone (deleted app
     * files, recordings from another phone). The gallery name only has second precision, so the
     * sidecar/tracks are matched within that second.
     */
    fun find(context: Context, video: RekVideo): RecordingTracks? {
        val approxId = video.file?.let { idFromName(it.name) } ?: idFromName(video.name) ?: return null
        return findIn(dir(context), approxId)
    }

    /**
     * Finds the tracks by the exact recording id (Beta 21 fix): the cleanup service receives
     * the id the UI already resolved, so it must not re-derive it from a gallery name it does
     * not have — a MediaStore video has no file, and reconstructing it with an empty name made
     * every gallery cleanup fail with "voice track not found" even for new recordings.
     */
    fun findById(context: Context, id: Long): RecordingTracks? =
        if (id > 0) findIn(dir(context), id) else null

    /** Resolution core over the recordings dir; [approxId] may be second-rounded (gallery name). */
    fun findIn(dir: File, approxId: Long): RecordingTracks? {
        // Sidecar first (exact), searching the second the gallery name was rounded to.
        for (id in candidates(dir, approxId)) {
            val sidecar = File(dir, "${id}_tracks.properties")
            if (!sidecar.exists()) continue
            val p = Properties()
            runCatching { sidecar.inputStream().use { p.load(it) } }.getOrNull() ?: continue
            val raw = p.getProperty("rawVoice")?.let { File(dir, it) }?.takeIf { it.exists() } ?: continue
            return RecordingTracks(
                id = id, rawVoice = raw,
                treatedVoice = p.getProperty("treatedVoice")?.let { File(dir, it) }?.takeIf { it.exists() },
                internal = p.getProperty("internal")?.let { File(dir, it) }?.takeIf { it.exists() },
                call = p.getProperty("call")?.let { File(dir, it) }?.takeIf { it.exists() },
                rate = p.getProperty("rate")?.toIntOrNull() ?: 48000,
                micOffsetUs = p.getProperty("micOffsetUs")?.toLongOrNull() ?: 0,
                internalOffsetUs = p.getProperty("internalOffsetUs")?.toLongOrNull() ?: 0,
                callOffsetUs = p.getProperty("callOffsetUs")?.toLongOrNull() ?: 0,
                voiceMix = p.getProperty("voiceMix")?.toFloatOrNull() ?: 1f,
                gameMix = p.getProperty("gameMix")?.toFloatOrNull() ?: 0.65f,
                callMix = p.getProperty("callMix")?.toFloatOrNull() ?: 0.65f,
                masterMix = p.getProperty("masterMix")?.toFloatOrNull() ?: 1f,
                duckDb = p.getProperty("duckDb")?.toFloatOrNull() ?: 0f,
                voiceMutes = MuteAutomation.decode(p.getProperty("voiceMutes")),
                gameMutes = MuteAutomation.decode(p.getProperty("gameMutes")),
                callMutes = MuteAutomation.decode(p.getProperty("callMutes")),
                gameGainAutomation = GainAutomation.decode(p.getProperty("gameGainAutomation")),
                callGainAutomation = GainAutomation.decode(p.getProperty("callGainAutomation")),
                autoBalance = p.getProperty("autoBalance")?.toBoolean() ?: false,
                gainDb = p.getProperty("gainDb")?.toFloatOrNull() ?: 12f,
                agc = p.getProperty("agc")?.toBoolean() ?: true,
                gateMode = p.getProperty("gateMode") ?: "STANDARD",
                exact = true
            )
        }
        // Pre-Beta-21 fallback: track files by name, default offsets/settings.
        for (id in candidates(dir, approxId)) {
            val raw = listOf("${id}_voice_merged.wav", "${id}_original.wav", "${id}_shell_mic.wav")
                .map { File(dir, it) }.firstOrNull { it.exists() && WavFiles.samples(it) > 0 } ?: continue
            val treated = listOf("${id}_treated_shizuku.wav", "${id}_treated.wav")
                .map { File(dir, it) }.firstOrNull { it.exists() && WavFiles.samples(it) > 0 }
            val internal = listOf("${id}_shell_call.wav", "${id}_internal.wav", "${id}_playback.wav")
                .map { File(dir, it) }.firstOrNull { it.exists() && WavFiles.samples(it) > 0 }
                ?: dir.listFiles { f -> f.name.startsWith("${id}_") && f.name.endsWith(".wav") }
                    ?.firstOrNull { it != raw && it != treated && WavFiles.samples(it) > 0 }
            return RecordingTracks(id = id, rawVoice = raw, treatedVoice = treated, internal = internal, exact = false)
        }
        return null
    }

    /** Ids present in the recordings dir within ±1 s of [approxId], closest first. */
    private fun candidates(dir: File, approxId: Long): List<Long> {
        val ids = sortedSetOf<Long>()
        dir.listFiles()?.forEach { f ->
            Regex("^(\\d+)_").find(f.name)?.groupValues?.get(1)?.toLongOrNull()?.let { ids.add(it) }
        }
        return ids.filter { kotlin.math.abs(it - approxId) <= 1000 }.sortedBy { kotlin.math.abs(it - approxId) }
    }

    fun galleryName(id: Long, suffix: String = ""): String =
        "REK_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(id)) + suffix + ".mp4"
}
