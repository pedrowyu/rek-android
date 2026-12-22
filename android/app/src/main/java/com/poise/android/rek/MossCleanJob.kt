package com.poise.android.rek

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.sqrt

/**
 * "Limpar ruído (IA)" job (Beta 21): MossFormer2 on the microphone track only, remixed with the
 * untouched internal track into a NEW gallery copy. The original recording is never modified.
 * Runs as a foreground service so a long cleanup survives leaving the app; cancellable.
 */
class MossCleanService : Service() {
    data class State(
        val running: Boolean = false,
        val recordingId: Long? = null,
        val phase: String = "",
        val progress: Float? = null,
        val doneGalleryUri: String? = null,
        val error: String? = null,
        /** MossFormer2 timing/skip summary of the last cleanup, for diagnosis. */
        val detail: String? = null
    )

    companion object {
        /** Error codes shown localized by the UI; never raw English in a PT-BR dialog. */
        const val ERR_VOICE_TRACK_NOT_FOUND = "voice_track_not_found"
        const val ERR_MODEL_NOT_DOWNLOADED = "model_not_downloaded"
        const val ERR_NO_SOURCE_VIDEO = "no_source_video"
        const val ERR_EMPTY_VOICE_TRACK = "empty_voice_track"
        const val ERR_CANCELLED = "cancelled"

        val state = MutableStateFlow(State())
        private val cancelFlag = AtomicBoolean(false)

        fun start(context: Context, video: RekVideo, tracks: RecordingTracks) {
            cancelFlag.set(false)
            state.value = State(running = true, recordingId = tracks.id, phase = "start", progress = 0f)
            val intent = Intent(context, MossCleanService::class.java)
                .putExtra("videoUri", video.uri.toString())
                .putExtra("videoFile", video.file?.absolutePath)
                .putExtra("videoName", video.name)
                .putExtra("recordingId", tracks.id)
            ContextCompat.startForegroundService(context, intent)
        }

        fun cancel() { cancelFlag.set(true) }
        fun clearResult() { if (!state.value.running) state.value = State() }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundWithNotification()
        val videoUri = intent?.getStringExtra("videoUri")?.let { Uri.parse(it) }
        val videoFile = intent?.getStringExtra("videoFile")?.let { File(it) }
        val videoName = intent?.getStringExtra("videoName") ?: ""
        val recordingId = intent?.getLongExtra("recordingId", -1L) ?: -1L
        thread(name = "REK mossformer") {
            try {
                val uri = runJob(videoUri, videoFile, videoName, recordingId)
                state.value = State(running = false, recordingId = recordingId, phase = "done",
                    progress = 1f, doneGalleryUri = uri.toString())
            } catch (e: Exception) {
                state.value = State(running = false, recordingId = recordingId, phase = "error",
                    error = if (cancelFlag.get()) ERR_CANCELLED else (e.message ?: e.javaClass.simpleName))
            } finally {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun runJob(videoUri: Uri?, videoFile: File?, videoName: String, recordingId: Long): Uri {
        // Resolve by the exact id the UI already found. Re-deriving it from the video name
        // broke gallery recordings: a MediaStore video has no file, so the reconstructed
        // name was empty and find() returned null for every new gallery recording.
        val video = RekVideo(videoUri ?: Uri.fromFile(videoFile), videoFile,
            videoFile?.name ?: videoName, recordingId, 0, 0)
        val tracks = RecordingTracksStore.findById(this, recordingId)
            ?: RecordingTracksStore.find(this, video)
            ?: error(ERR_VOICE_TRACK_NOT_FOUND)
        check(MossFormerModel.isInstalled(this)) { ERR_MODEL_NOT_DOWNLOADED }
        val work = File(cacheDir, "moss-clean").apply { mkdirs() }
        val sourceCopy = File(work, "${tracks.id}_source.mp4")
        val cleanedRaw = File(work, "${tracks.id}_moss_raw.wav")
        val cleanedTreated = File(work, "${tracks.id}_moss_treated.wav")
        val output = File(work, "${tracks.id}_limpo.mp4")
        try {
            state.value = state.value.copy(phase = "copy", progress = 0.01f)
            copySource(videoUri, videoFile, sourceCopy)
            state.value = state.value.copy(phase = "clean", progress = 0.02f)
            MossFormerCleaner(MossFormerModel.file(this)).use { cleaner ->
                cleaner.cleanFile(tracks.rawVoice, cleanedRaw, cancelFlag) { f ->
                    state.value = state.value.copy(phase = "clean", progress = 0.02f + f * 0.76f)
                }
                state.value = state.value.copy(detail = cleaner.lastStats.summary())
            }
            check(!cancelFlag.get()) { ERR_CANCELLED }
            state.value = state.value.copy(phase = "level", progress = 0.8f)
            // Same gain/AGC/limiter chain the treated track got, minus the live denoiser:
            // MossFormer2 replaces it on the raw voice instead of stacking on top of it.
            WavFiles.processVoice(cleanedRaw, cleanedTreated, tracks.rate, 480, null,
                tracks.gainDb, tracks.agc)
            state.value = state.value.copy(phase = "remix", progress = 0.84f)
            // Split recordings remix game + call untouched at their saved levels; the
            // cleanup still processes only the microphone track.
            Mp4Audio.join(sourceCopy, cleanedTreated, tracks.internal, tracks.rate,
                tracks.micOffsetUs, 0, tracks.internalOffsetUs, output,
                tracks.voiceMix, tracks.gameMix, tracks.masterMix, tracks.duckDb,
                tracks.autoBalance, null, null,
                call = tracks.call, callOffsetUs = tracks.callOffsetUs, callMix = tracks.callMix,
                voiceMutes = tracks.voiceMutes, gameMutes = tracks.gameMutes,
                callMutes = tracks.callMutes, gameGainAutomation = tracks.gameGainAutomation, callGainAutomation = tracks.callGainAutomation,
                progress = { f ->
                    state.value = state.value.copy(phase = "remix", progress = 0.84f + f * 0.15f)
                })
            check(!cancelFlag.get()) { ERR_CANCELLED }
            state.value = state.value.copy(phase = "save", progress = 0.99f)
            return GalleryExport.saveVideoNamed(this, output,
                RecordingTracksStore.galleryName(tracks.id, "_limpo"))
        } finally {
            sourceCopy.delete(); cleanedRaw.delete(); cleanedTreated.delete(); output.delete()
        }
    }

    private fun copySource(uri: Uri?, file: File?, target: File) {
        if (file != null && file.exists()) {
            file.inputStream().use { input -> target.outputStream().use { input.copyTo(it, 1 shl 20) } }
            return
        }
        checkNotNull(uri) { ERR_NO_SOURCE_VIDEO }
        checkNotNull(contentResolver.openInputStream(uri)).use { input ->
            target.outputStream().use { input.copyTo(it, 1 shl 20) }
        }
    }

    private fun startForegroundWithNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(
                "rek_clean", "REK", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(this, 7,
            Intent(this, RekActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification: Notification = NotificationCompat.Builder(this, "rek_clean")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("REK")
            .setContentText("Limpando ruído da voz (IA)… / Cleaning voice noise (AI)…")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(42, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(42, notification)
        }
    }
}

/** 15-second A/B preview: original mix vs MossFormer2-cleaned mix, rendered as WAV files. */
object MossPreview {
    data class Result(val original: File, val cleaned: File, val startSeconds: Long)

    fun render(context: Context, tracks: RecordingTracks, cancel: AtomicBoolean): Result {
        check(MossFormerModel.isInstalled(context)) { MossCleanService.ERR_MODEL_NOT_DOWNLOADED }
        val rate = tracks.rate
        val segmentSamples = 15 * rate
        val start = bestSegmentStart(tracks.rawVoice, rate, segmentSamples)
        val rawSegment = readPcm(tracks.rawVoice, start, segmentSamples)
        val cleanedVoice = MossFormerCleaner(MossFormerModel.file(context)).use { it.clean(rawSegment, cancel) }
        val cleanedLeveled = level(cleanedVoice, tracks)
        val originalVoice = tracks.treatedVoice
            ?.let { readPcm(it, start, segmentSamples) }
            ?: level(rawSegment, tracks)
        val internal = tracks.internal?.let {
            val internalStart = (start + (tracks.micOffsetUs - tracks.internalOffsetUs) * rate / 1_000_000L)
                .coerceAtLeast(0)
            readPcm(it, internalStart, segmentSamples)
        }
        // Split recordings: the call joins both preview mixes unprocessed, as in the remix.
        val call = tracks.call?.let {
            val callStart = (start + (tracks.micOffsetUs - tracks.callOffsetUs) * rate / 1_000_000L)
                .coerceAtLeast(0)
            readPcm(it, callStart, segmentSamples)
        }
        val dir = File(context.cacheDir, "moss-preview").apply { mkdirs() }
        val originalFile = File(dir, "preview_original.wav")
        val cleanedFile = File(dir, "preview_limpo.wav")
        // Preview segment position on the video timeline, so mixer mute stretches
        // silence the same parts here as in the final MP4 and the cleanup remix.
        val segmentStartUs = tracks.micOffsetUs + start * 1_000_000L / rate
        writeMix(originalFile, originalVoice, internal, call, tracks, segmentStartUs)
        writeMix(cleanedFile, cleanedLeveled, internal, call, tracks, segmentStartUs)
        return Result(originalFile, cleanedFile, start / rate)
    }

    private fun level(samples: FloatArray, tracks: RecordingTracks): FloatArray {
        val gain = MicGain(tracks.gainDb, tracks.agc, tracks.rate)
        val out = FloatArray(samples.size)
        var pos = 0
        while (pos < samples.size) {
            val n = minOf(480, samples.size - pos)
            val processed = gain.process(samples.copyOfRange(pos, pos + n))
            processed.copyInto(out, pos)
            pos += n
        }
        return out
    }

    private fun writeMix(file: File, voice: FloatArray, internal: FloatArray?, call: FloatArray?,
                         tracks: RecordingTracks, segmentStartUs: Long = 0) {
        WavWriter(file, tracks.rate).use { writer ->
            val out = FloatArray(voice.size)
            for (i in voice.indices) {
                val atUs = segmentStartUs + i * 1_000_000L / tracks.rate
                val v = (voice[i] * 32767f).toInt()
                val g = internal?.getOrNull(i)?.let { (it * 32767f).toInt() } ?: 0
                val c = call?.getOrNull(i)?.let { (it * 32767f).toInt() } ?: 0
                out[i] = MixMath.sample3(v, g, c,
                    MuteAutomation.gain(tracks.voiceMix, tracks.voiceMutes, atUs),
                    MuteAutomation.gain(tracks.gameMix, tracks.gameMutes, atUs) *
                        GainAutomation.gainAt(tracks.gameGainAutomation, atUs),
                    MuteAutomation.gain(tracks.callMix, tracks.callMutes, atUs) * GainAutomation.gainAt(tracks.callGainAutomation, atUs),
                    tracks.masterMix) / 32767f
            }
            writer.write(out)
        }
    }

    /** Start of the loudest [segmentSamples] stretch of voice, so the preview has speech in it. */
    fun bestSegmentStart(rawWav: File, rate: Int, segmentSamples: Int): Long {
        val total = WavFiles.samples(rawWav)
        if (total <= segmentSamples) return 0
        val block = rate // 1 s blocks
        val energies = mutableListOf<Double>()
        RandomAccessFile(rawWav, "r").use { input ->
            val bytes = ByteArray(block * 2)
            var pos = 0L
            while (pos + block <= total) {
                input.seek(44 + pos * 2)
                input.readFully(bytes)
                var sum = 0.0
                for (i in 0 until block) {
                    val v = ((bytes[i * 2].toInt() and 0xff) or (bytes[i * 2 + 1].toInt() shl 8)).toShort()
                    sum += v.toDouble() * v
                }
                energies.add(sqrt(sum / block))
                pos += block
            }
        }
        val windowBlocks = (segmentSamples / block).coerceAtLeast(1)
        var best = 0; var bestScore = -1.0
        for (i in 0..energies.size - windowBlocks) {
            var score = 0.0
            for (j in 0 until windowBlocks) score += energies[i + j]
            if (score > bestScore) { bestScore = score; best = i }
        }
        return minOf(best.toLong() * block, total - segmentSamples)
    }

    fun readPcm(file: File, startSample: Long, count: Int): FloatArray {
        val total = WavFiles.samples(file)
        val out = FloatArray(count)
        val available = minOf(count.toLong(), (total - startSample).coerceAtLeast(0)).toInt()
        if (available <= 0) return out
        val bytes = ByteArray(available * 2)
        RandomAccessFile(file, "r").use { input ->
            input.seek(44 + startSample * 2)
            input.readFully(bytes)
        }
        for (i in 0 until available) {
            val v = (bytes[i * 2].toInt() and 0xff) or (bytes[i * 2 + 1].toInt() shl 8)
            out[i] = v.toShort() / 32768f
        }
        return out
    }
}
