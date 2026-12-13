package com.poise.android.rek

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.File
import kotlin.math.min

/** A single user-authorized projection; no system volume or routing changes. */
data class VideoSettings(val edge: Int = 1920, val fps: Int = 30, val bitrateMbps: Int = 8)

class ScreenCapture(private val context: Context, private val projection: MediaProjection, private val file: File, private val settings: VideoSettings = VideoSettings()) {
    private var recorder: MediaRecorder? = null
    private var display: VirtualDisplay? = null
    private var started = false
    var startedNs = 0L
        private set

    @Suppress("DEPRECATION")
    fun start() {
        val metrics = DisplayMetrics()
        context.getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(metrics)
        val scale = min(1.0, settings.edge.coerceIn(640, 2400).toDouble() / maxOf(metrics.widthPixels, metrics.heightPixels))
        val w = ((metrics.widthPixels * scale).toInt() / 2 * 2).coerceAtLeast(2)
        val h = ((metrics.heightPixels * scale).toInt() / 2 * 2).coerceAtLeast(2)
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        recorder = r
        r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        r.setVideoSize(w, h)
        r.setVideoFrameRate(settings.fps.coerceIn(24, 60))
        r.setVideoEncodingBitRate(settings.bitrateMbps.coerceIn(2, 24) * 1_000_000)
        r.setOutputFile(file.absolutePath)
        r.prepare()
        display = projection.createVirtualDisplay("REK screen", w, h, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null)
        check(display != null)
        r.start()
        startedNs = SystemClock.elapsedRealtimeNanos()
        started = true
    }

    fun finish(): File? {
        val valid = started && runCatching { recorder?.stop() }.isSuccess
        started = false
        runCatching { display?.release() }; display = null
        runCatching { recorder?.release() }; recorder = null
        return if (valid && file.length() > 0) file else { file.delete(); null }
    }
}
