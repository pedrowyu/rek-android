package com.poise.android.rek

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.media.FaceDetector
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt

/** Only relative motion is retained. No image, identity template, or facial
 * landmarks are saved, logged, or sent to any service. */
internal data class AvatarMotion(
    val x: Float = 0f, val y: Float = 0f, val roll: Float = 0f,
    val scale: Float = 1f, val at: Long = 0L
) {
    fun valid(now: Long) = at > 0 && now >= at && now-at <= 1200L
    fun softened(target: AvatarMotion, weight: Float = .32f): AvatarMotion {
        val w = weight.coerceIn(0f,1f)
        fun lerp(a: Float,b: Float) = a+(b-a)*w
        return AvatarMotion(lerp(x,target.x),lerp(y,target.y),lerp(roll,target.roll),
            lerp(scale,target.scale),target.at)
    }
}

internal class AvatarMotionCalibration {
    private var centerX: Float? = null
    private var centerY: Float = 0f
    private var eyeDistance: Float = 0f
    private var roll: Float = 0f

    fun sample(x: Float,y: Float,eye: Float,angle: Float,now: Long): AvatarMotion? {
        if (!x.isFinite() || !y.isFinite() || !eye.isFinite() || !angle.isFinite() || eye < .02f) return null
        val origin = centerX ?: run {
            centerX = x; centerY = y; eyeDistance = eye; roll = angle
            return AvatarMotion(at = now)
        }
        return AvatarMotion((x-origin).coerceIn(-.22f,.22f),(y-centerY).coerceIn(-.22f,.22f),
            (angle-roll).coerceIn(-20f,20f),(eye/eyeDistance).coerceIn(.8f,1.2f),now)
    }
    fun reset() { centerX = null }
}

/** Lightweight built-in FaceDetector. No dependency with network/analytics.
 * Camera2 is already bounded; only one image is processed on its worker at a time.
 * Pixel data never reaches the video compositor. */
internal class LiveFaceMotion(context: Context, rotation: Int) {
    private val closed = AtomicBoolean(false)
    private val reset = AtomicBoolean(false)
    private val failed = AtomicBoolean(false)
    private val latest = AtomicReference(AvatarMotion())
    private val calibration = AvatarMotionCalibration()
    private var detector: FaceDetector? = null
    private var detectorW = 0
    private var detectorH = 0
    private var lastDetection = 0L
    private val faces = arrayOfNulls<FaceDetector.Face>(1)
    private val source = LiveCameraSource(context,LiveCameraConfig(front = true,mirror = true,rotation = rotation),
        { frame -> consume(frame) }, { failed.set(true); latest.set(AvatarMotion()) })

    fun start() { source.start() }
    fun current(now: Long): AvatarMotion = latest.get().takeIf { it.valid(now) } ?: AvatarMotion()
    fun failed() = failed.get()
    fun recalibrate() { reset.set(true); latest.set(AvatarMotion()) }

    private fun consume(frame: Bitmap) {
        var scaled: Bitmap? = null
        var rgb: Bitmap? = null
        try {
            val now = SystemClock.elapsedRealtime()
            if (closed.get() || now-lastDetection < 200L) return
            lastDetection = now
            if (reset.getAndSet(false)) calibration.reset()
            val factor = minOf(1f,320f/maxOf(frame.width,frame.height))
            val w = ((frame.width*factor).roundToInt()/2*2).coerceAtLeast(2)
            val h = ((frame.height*factor).roundToInt()/2*2).coerceAtLeast(2)
            val image = Bitmap.createScaledBitmap(frame,w,h,true)
            scaled = image
            val input = checkNotNull(image.copy(Bitmap.Config.RGB_565,false))
            rgb = input
            if (detector == null || w != detectorW || h != detectorH) {
                detector = FaceDetector(w,h,1); detectorW = w; detectorH = h
                calibration.reset()
            }
            faces[0] = null
            if (detector!!.findFaces(input,faces) > 0) {
                val face = faces[0] ?: return
                if (face.confidence() >= FaceDetector.Face.CONFIDENCE_THRESHOLD) {
                    val point = PointF()
                    face.getMidPoint(point)
                    val target = calibration.sample(point.x/w,point.y/h,face.eyesDistance()/w,
                        face.pose(FaceDetector.Face.EULER_Z),now)
                    if (target != null && !closed.get()) latest.set(latest.get().softened(target))
                }
            }
        } catch (_: Exception) {
            failed.set(true); latest.set(AvatarMotion()); close()
        } finally {
            faces[0] = null
            rgb?.recycle()
            if (scaled !== frame) scaled?.recycle()
            frame.recycle()
        }
    }

    fun close() { if (closed.compareAndSet(false,true)) source.close() }
}

/** Render the chosen PNG with bounded 2D motion. A padded common canvas keeps
 * the bounding box fixed during the animation. Not a Live2D or VRM rig. */
internal object LiveMotionRenderer {
    fun render(image: Bitmap, motion: AvatarMotion, strength: Float): Bitmap {
        val w = image.width
        val h = image.height
        val pad = (maxOf(w,h)*.35f).roundToInt().coerceAtLeast(1)
        val result = Bitmap.createBitmap(w+2*pad,h+2*pad,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val cx = result.width/2f
        val cy = result.height/2f
        val amount = strength.coerceIn(0f,1f)
        canvas.translate(cx + motion.x*w*amount,cy + motion.y*h*amount)
        canvas.rotate(motion.roll*amount)
        val zoom = 1f+(motion.scale-1f)*amount
        canvas.scale(zoom,zoom)
        canvas.drawBitmap(image,null,RectF(-w/2f,-h/2f,w/2f,h/2f),
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        return result
    }

    fun changed(a: AvatarMotion?, b: AvatarMotion): Boolean = a == null ||
        abs(a.x-b.x) > .006f || abs(a.y-b.y) > .006f ||
        abs(a.roll-b.roll) > .6f || abs(a.scale-b.scale) > .012f ||
        (a.at == 0L) != (b.at == 0L)
}
