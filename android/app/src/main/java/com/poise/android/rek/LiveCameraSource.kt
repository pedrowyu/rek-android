package com.poise.android.rek

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

internal data class LiveCameraConfig(
    val front: Boolean = true, val mirror: Boolean = true,
    val rotation: Int = 0,
    val placement: LiveLayerPlacement = LiveLayerPlacement(x = 100f, y = 100f, size = 28f)
) {
    fun sanitized() = copy(rotation = rotation.takeIf { it in listOf(0,90,180,270) } ?: 0,
        placement = placement.copy(keyGreen = false).sanitized())
}

internal object LiveCameraMath {
    fun rotation(sensor: Int, display: Int, front: Boolean): Int =
        ((sensor - display * (if (front) -1 else 1)) % 360 + 360) % 360

    /** Limited-range BT.601 YUV420 conversion, with clipping at the byte boundary. */
    fun argb(y: Int, u: Int, v: Int): Int {
        val c = (y - 16).coerceAtLeast(0)
        val d = u - 128
        val e = v - 128
        val r = ((298*c + 409*e + 128) shr 8).coerceIn(0,255)
        val g = ((298*c - 100*d - 208*e + 128) shr 8).coerceIn(0,255)
        val b = ((298*c + 516*d + 128) shr 8).coerceIn(0,255)
        return (0xff shl 24) or (r shl 16) or (g shl 8) or b
    }
}

/** Camera2 video-only source. Explicit permission and camera FGS type are owned
 * by the live session. Latest frames are bounded, converted off the UI thread,
 * and never written to storage. No additional microphone capture. */
internal class LiveCameraSource(private val context: Context, config: LiveCameraConfig,
    private val onFrame: (Bitmap) -> Unit, private val onFailure: () -> Unit) {
    private val cfg = config.sanitized()
    private val main = Handler(Looper.getMainLooper())
    private val worker = HandlerThread("REK facecam").also { it.start() }
    private val handler = Handler(worker.looper)
    private val closed = AtomicBoolean(false)
    private val failed = AtomicBoolean(false)
    private var opening = false
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var lastFrame = 0L
    private var sensorRotation = 0
    private var pixels = IntArray(0)

    @SuppressLint("MissingPermission")
    fun start() {
        handler.post {
            if (closed.get()) { release(); return@post }
            try {
                check(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
                val manager = context.getSystemService(CameraManager::class.java)
                val facing = if (cfg.front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
                val id = manager.cameraIdList.firstOrNull {
                    manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == facing
                } ?: error("Camera unavailable")
                val characteristics = manager.getCameraCharacteristics(id)
                sensorRotation = LiveCameraMath.rotation(
                    characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0, cfg.rotation, cfg.front)
                val map = checkNotNull(characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP))
                val sizes = map.getOutputSizes(ImageFormat.YUV_420_888).orEmpty().filter {
                    it.width in 160..640 && it.height in 120..640 && it.width.toLong()*it.height <= 640L*480L
                }
                val size = sizes.maxWithOrNull(compareBy<Size> { it.width.toLong()*it.height }
                    .thenBy { -abs(it.width.toFloat()/it.height - 4f/3f) }) ?: error("No small camera output")
                val images = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 3)
                reader = images
                images.setOnImageAvailableListener({ source ->
                    try {
                        source.acquireLatestImage()?.use { image ->
                            val now = SystemClock.elapsedRealtime()
                            if (closed.get() || now - lastFrame < 100L) return@use
                            val bitmap = convert(image)
                            lastFrame = now
                            if (closed.get()) bitmap.recycle() else onFrame(bitmap)
                        }
                    } catch (_: Exception) { if (!closed.get()) fail() }
                }, handler)
                opening = true
                try {
                    manager.openCamera(id, object : CameraDevice.StateCallback() {
                        override fun onOpened(device: CameraDevice) {
                            opening = false
                            if (closed.get()) { device.close(); release(); return }
                            camera = device
                            try {
                                @Suppress("DEPRECATION")
                                device.createCaptureSession(listOf(images.surface), object : CameraCaptureSession.StateCallback() {
                                    override fun onConfigured(capture: CameraCaptureSession) {
                                        if (closed.get()) { capture.close(); return }
                                        session = capture
                                        try {
                                            val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                                addTarget(images.surface)
                                                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                            }.build()
                                            capture.setRepeatingRequest(request, null, handler)
                                            lastFrame = SystemClock.elapsedRealtime()
                                            watchFrames()
                                        } catch (_: Exception) { fail() }
                                    }
                                    override fun onConfigureFailed(capture: CameraCaptureSession) {
                                        capture.close(); fail()
                                    }
                                }, handler)
                            } catch (_: Exception) { fail() }
                        }
                        override fun onDisconnected(device: CameraDevice) {
                            opening = false; device.close(); if (closed.get()) release() else fail()
                        }
                        override fun onError(device: CameraDevice, error: Int) {
                            opening = false; device.close(); if (closed.get()) release() else fail()
                        }
                    }, handler)
                } catch (e: Exception) { opening = false; throw e }
            } catch (_: Exception) { fail() }
        }
    }

    private fun watchFrames() {
        handler.postDelayed({
            if (!closed.get()) {
                if (SystemClock.elapsedRealtime() - lastFrame > 5000) fail() else watchFrames()
            }
        }, 1000)
    }

    private fun convert(image: Image): Bitmap {
        val crop = image.cropRect
        val w = crop.width()
        val h = crop.height()
        require(w > 0 && h > 0 && w.toLong()*h <= 640L*480L)
        if (pixels.size != w*h) pixels = IntArray(w*h)
        val planes = image.planes
        val yp = planes[0]; val up = planes[1]; val vp = planes[2]
        val yb = yp.buffer; val ub = up.buffer; val vb = vp.buffer
        val yo = yb.position(); val uo = ub.position(); val vo = vb.position()
        for (y in 0 until h) {
            val srcY = crop.top + y
            val yr = yo + srcY * yp.rowStride
            val ur = uo + srcY/2 * up.rowStride
            val vr = vo + srcY/2 * vp.rowStride
            for (x in 0 until w) {
                val srcX = crop.left + x
                val yy = yb.get(yr + srcX*yp.pixelStride).toInt() and 255
                val uu = ub.get(ur + srcX/2*up.pixelStride).toInt() and 255
                val vv = vb.get(vr + srcX/2*vp.pixelStride).toInt() and 255
                pixels[y*w+x] = LiveCameraMath.argb(yy,uu,vv)
            }
        }
        val bitmap = Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888)
        if (sensorRotation == 0 && !cfg.mirror) return bitmap
        val matrix = Matrix().apply {
            postRotate(sensorRotation.toFloat())
            if (cfg.mirror) postScale(-1f,1f)
        }
        return try {
            Bitmap.createBitmap(bitmap,0,0,w,h,matrix,true).also { if (it !== bitmap) bitmap.recycle() }
        } catch (e: Exception) { bitmap.recycle(); throw e }
    }

    private fun fail() {
        if (!closed.get() && failed.compareAndSet(false,true)) main.post {
            onFailure()
        }
        // Release the resources immediately, even if the service callback is delayed.
        close()
    }

    fun close() {
        if (closed.compareAndSet(false,true)) handler.post { release() }
    }

    private fun release() {
        runCatching { session?.close() }; session = null
        runCatching { camera?.close() }; camera = null
        runCatching { reader?.setOnImageAvailableListener(null,null) }
        runCatching { reader?.close() }; reader = null
        pixels = IntArray(0)
        // An outstanding open must still deliver its callback, which closes the device.
        if (!opening) worker.quitSafely()
    }
}
