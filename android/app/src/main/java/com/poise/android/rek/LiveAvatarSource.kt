package com.poise.android.rek

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.AtomicFile
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

internal data class LiveAvatarConfig(
    val placement: LiveLayerPlacement = LiveLayerPlacement(x = 0f, y = 100f, size = 28f),
    val thresholdDb: Float = -38f,
    val holdMs: Int = 220,
    val tracking: Boolean = false, val motionStrength: Float = .7f
) {
    fun sanitized() = copy(placement = placement.copy(keyGreen = false).sanitized(),
        thresholdDb = thresholdDb.takeIf { it.isFinite() }?.coerceIn(-65f,-12f) ?: -38f,
        holdMs = holdMs.coerceIn(80,600),
        motionStrength = motionStrength.takeIf { it.isFinite() }?.coerceIn(0f,1f) ?: .7f)
}

internal enum class AvatarPose(val filename: String) { IDLE("idle.png"), TALK("talk.png") }

internal object LiveAvatarAssets {
    private fun file(context: Context, pose: AvatarPose) =
        File(File(context.noBackupFilesDir,"live_avatar").also { it.mkdirs() },pose.filename)

    fun importImage(context: Context, pose: AvatarPose, uri: Uri) =
        LiveSceneAssets.importTo(context,file(context,pose),uri,maxSide = 512,pngOnly = true)

    fun load(context: Context, pose: AvatarPose): Bitmap? = runCatching {
        AtomicFile(file(context,pose)).openRead().use { BitmapFactory.decodeStream(it) }
    }.getOrNull()

    fun ready(context: Context): Boolean = AvatarPose.values().all { pose ->
        val image = load(context,pose)
        image?.recycle()
        image != null
    }

    /** Center both poses on a common canvas, aligned at the bottom; no size jump
     * when switching images with different dimensions. */
    fun pair(context: Context): Pair<Bitmap,Bitmap> {
        val idle = checkNotNull(load(context,AvatarPose.IDLE))
        var talk: Bitmap? = null
        var a: Bitmap? = null
        var b: Bitmap? = null
        try {
            val spoken = checkNotNull(load(context,AvatarPose.TALK))
            talk = spoken
            val w = maxOf(idle.width,spoken.width)
            val h = maxOf(idle.height,spoken.height)
            fun normalize(source: Bitmap): Bitmap {
                val out = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
                val x = (w-source.width)/2f
                val y = (h-source.height).toFloat()
                Canvas(out).drawBitmap(source,null,RectF(x,y,x+source.width,y+source.height),
                    Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                return out
            }
            val first = normalize(idle); a = first
            val second = normalize(spoken); b = second
            return first to second
        } catch (e: Exception) {
            a?.recycle(); b?.recycle(); throw e
        } finally { idle.recycle(); talk?.recycle() }
    }
}

/** Hysteresis + release hold. Null/muted/stale input closes immediately. */
internal class LiveAvatarGate {
    private var talking = false
    private var lastAbove = 0L
    fun update(peak: Float?, now: Long, thresholdDb: Float, holdMs: Int): Boolean {
        if (peak == null || !peak.isFinite()) {
            talking = false
            lastAbove = 0L
            return false
        }
        val threshold = if (talking) thresholdDb - 4f else thresholdDb
        if (peak >= threshold) { lastAbove = now; talking = true }
        else if (talking && now - lastAbove >= holdMs) talking = false
        return talking
    }
}

/** The worker owns both PNGs, optionally uses local camera motion,
 * and never opens a second microphone. */
internal class LiveAvatarSource(private val context: Context,
    private val settings: () -> LiveStatus, private val onFrame: (Bitmap,Boolean) -> Unit,
    private val onFailure: () -> Unit,
    private val tracker: LiveFaceMotion? = null,
    private val onTracking: (String) -> Unit = {}) {
    private val worker = HandlerThread("REK PNGTuber").also { it.start() }
    private val handler = Handler(worker.looper)
    private val closed = AtomicBoolean(false)
    private val gate = LiveAvatarGate()
    private var idle: Bitmap? = null
    private var talk: Bitmap? = null
    private var lastPose: Boolean? = null
    private var lastMotion: AvatarMotion? = null
    private var lastStrength = -1f
    private var lastTracking: String? = null

    fun recalibrate() { tracker?.recalibrate() }

    fun start() {
        handler.post {
            try {
                if (closed.get()) return@post
                val pair = LiveAvatarAssets.pair(context)
                idle = pair.first; talk = pair.second
                if (closed.get()) return@post
                tracker?.start()
                tick()
            } catch (_: Exception) { fail() }
        }
    }

    private fun tick() {
        if (closed.get()) return
        try {
            val s = settings()
            val now = SystemClock.elapsedRealtime()
            val peak = if (s.phase != "live" || s.muted || s.voiceMuted || s.micIssue != null ||
                s.audio == "device" || s.voicePeakAt <= 0 || now - s.voicePeakAt > 350) null else s.voicePeakDb
            val speaking = gate.update(peak,now,s.avatarConfig.thresholdDb,s.avatarConfig.holdMs)
            val motion = tracker?.current(now) ?: AvatarMotion()
            val tracking = s.avatarConfig.tracking
            val trackingState = if (!tracking) "off" else if (tracker == null || tracker.failed()) "unavailable"
                else if (motion.valid(now)) "active" else "searching"
            if (lastTracking != trackingState) {
                lastTracking = trackingState; onTracking(trackingState)
            }
            val strength = s.avatarConfig.motionStrength
            if (lastPose != speaking || (tracking && (LiveMotionRenderer.changed(lastMotion,motion) || lastStrength != strength))) {
                val image = checkNotNull(if (speaking) talk else idle)
                val frame = if (tracking) LiveMotionRenderer.render(image,motion,strength)
                    else checkNotNull(image.copy(Bitmap.Config.ARGB_8888,false))
                if (closed.get()) frame.recycle() else onFrame(frame,speaking)
                lastPose = speaking
                lastMotion = motion
                lastStrength = strength
            }
            if (!closed.get()) handler.postDelayed({ tick() },80)
        } catch (_: Exception) { fail() }
    }

    private fun fail() {
        if (!closed.get()) onFailure()
        close()
    }

    fun close() {
        if (closed.compareAndSet(false,true)) {
            tracker?.close()
            handler.post {
                handler.removeCallbacksAndMessages(null)
                idle?.recycle(); idle = null
                talk?.recycle(); talk = null
                worker.quitSafely()
            }
        }
    }
}
