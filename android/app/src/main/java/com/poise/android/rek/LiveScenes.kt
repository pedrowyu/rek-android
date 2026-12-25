package com.poise.android.rek

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.content.Context
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.SystemClock
import com.pedro.encoder.input.gl.render.filters.BaseFilterRender
import com.pedro.encoder.utils.gl.GlUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Scene IDs remain stable for local preferences and the service intent. */
internal enum class LiveSceneKind(val coversScreen: Boolean) {
    GAMEPLAY(false), OVERLAY(false), STARTING(true), BREAK(true), ENDING(true);

    fun label(pt: Boolean) = when (this) {
        GAMEPLAY -> "Gameplay"
        OVERLAY -> if (pt) "Gameplay + overlay" else "Gameplay + overlay"
        STARTING -> if (pt) "Começando" else "Starting soon"
        BREAK -> if (pt) "Intervalo" else "Intermission"
        ENDING -> if (pt) "Encerramento" else "Ending"
    }

    fun defaultTitle(pt: Boolean) = when (this) {
        GAMEPLAY -> ""
        OVERLAY -> if (pt) "AO VIVO" else "LIVE"
        STARTING -> if (pt) "A LIVE JÁ VAI COMEÇAR" else "STARTING SOON"
        BREAK -> if (pt) "VOLTO JÁ" else "BE RIGHT BACK"
        ENDING -> if (pt) "OBRIGADO POR ASSISTIR" else "THANKS FOR WATCHING"
    }

    fun defaultSubtitle(pt: Boolean) = when (this) {
        STARTING -> if (pt) "Prepare-se para a próxima partida." else "Get ready for the next match."
        BREAK -> if (pt) "Um pequeno intervalo." else "Taking a short break."
        ENDING -> if (pt) "Até a próxima live!" else "See you next time!"
        else -> ""
    }

    companion object {
        fun from(value: String?) = values().firstOrNull { it.name == value } ?: GAMEPLAY
    }
}

internal data class LiveSceneSpec(
    val kind: LiveSceneKind,
    val title: String = "",
    val subtitle: String = "",
    val top: Boolean = false,
    val frame: Boolean = false,
    val accent: String = "red",
    val imageEnabled: Boolean = false,
    val imageX: Float = 50f,
    val imageY: Float = 50f,
    val imageSize: Float = 40f,
    val imageOpacity: Float = 100f
) {
    fun sanitized(): LiveSceneSpec {
        fun clean(text: String, max: Int) = text.filterNot { it.isISOControl() }.trim().take(max)
        fun bound(value: Float, min: Float, max: Float, fallback: Float) =
            value.takeIf { it.isFinite() }?.coerceIn(min, max) ?: fallback
        return if (kind == LiveSceneKind.GAMEPLAY) LiveSceneSpec(kind) else copy(
            title = clean(title, 48), subtitle = clean(subtitle, 80),
            accent = accent.takeIf { it in setOf("red", "white", "violet", "blue") } ?: "red",
            imageX = bound(imageX, 0f, 100f, 50f), imageY = bound(imageY, 0f, 100f, 50f),
            imageSize = bound(imageSize, 5f, 100f, 40f), imageOpacity = bound(imageOpacity, 0f, 100f, 100f))
    }
}

/** Normalized placement uses the available area after aspect-preserving fit. */
internal object LiveImagePlacement {
    fun bounds(width: Float, height: Float, imageWidth: Float, imageHeight: Float,
               x: Float, y: Float, size: Float): FloatArray {
        require(width > 0 && height > 0 && imageWidth > 0 && imageHeight > 0)
        val scale = minOf(width / imageWidth, height / imageHeight) * size.coerceIn(5f, 100f) / 100f
        val w = imageWidth * scale
        val h = imageHeight * scale
        val left = (width - w) * x.coerceIn(0f, 100f) / 100f
        val top = (height - h) * y.coerceIn(0f, 100f) / 100f
        return floatArrayOf(left, top, left + w, top + h)
    }
}

/** Same artwork is used for the editor preview and the actual encoded overlay.
 * It never contains a mandatory brand/watermark. */
internal object LiveSceneRenderer {
    fun render(spec: LiveSceneSpec, width: Int, height: Int, image: Bitmap? = null): Bitmap {
        val scene = spec.sanitized()
        require(width in 2..1920 && height in 2..1920)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        if (scene.kind == LiveSceneKind.GAMEPLAY) return bitmap
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val w = width.toFloat()
        val h = height.toFloat()
        val u = minOf(w, h)
        val accent = when (scene.accent) {
            "white" -> Color.WHITE
            "violet" -> Color.rgb(165, 112, 255)
            "blue" -> Color.rgb(96, 195, 255)
            else -> Color.rgb(255, 75, 85)
        }
        val dark = Color.rgb(16, 16, 18)
        fun drawArtwork() {
            if (!scene.imageEnabled || image == null) return
            val b = LiveImagePlacement.bounds(w, h, image.width.toFloat(), image.height.toFloat(),
                scene.imageX, scene.imageY, scene.imageSize)
            val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                alpha = (scene.imageOpacity * 255f / 100f).toInt()
            }
            canvas.drawBitmap(image, null, RectF(b[0], b[1], b[2], b[3]), imagePaint)
        }
        fun text(value: String, centerX: Float, baseline: Float, size: Float, maxWidth: Float,
                 bold: Boolean, color: Int) {
            if (value.isBlank()) return
            paint.shader = null
            paint.style = Paint.Style.FILL
            paint.color = color
            paint.textAlign = Paint.Align.CENTER
            paint.typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
            paint.textSize = size
            val measured = paint.measureText(value)
            if (measured > maxWidth) paint.textSize *= maxWidth / measured
            canvas.drawText(value, centerX, baseline, paint)
        }
        if (scene.kind.coversScreen) {
            canvas.drawColor(dark)
            paint.shader = LinearGradient(0f, 0f, w, h,
                intArrayOf(Color.rgb(29, 15, 19), dark, Color.BLACK), null, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, w, h, paint)
            paint.shader = null
            drawArtwork()
            paint.color = accent
            val line = (u * .012f).coerceAtLeast(2f)
            canvas.drawRect(0f, 0f, w, line, paint)
            canvas.drawRect(w * .40f, h * .40f, w * .60f, h * .40f + line, paint)
            text(scene.title, w / 2, h * .52f, u * .083f, w * .87f, true, Color.WHITE)
            text(scene.subtitle, w / 2, h * .64f, u * .039f, w * .86f, false, Color.rgb(194,194,201))
        } else {
            drawArtwork()
            if (scene.frame) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = (u * .012f).coerceAtLeast(2f)
                paint.color = accent
                val inset = paint.strokeWidth / 2
                canvas.drawRect(inset, inset, w - inset, h - inset, paint)
                paint.style = Paint.Style.FILL
            }
            if (scene.title.isNotBlank() || scene.subtitle.isNotBlank()) {
                val margin = u * .035f
                val boxHeight = u * .18f
                val boxWidth = minOf(w - 2 * margin, maxOf(u * .65f, w * .42f))
                val y = if (scene.top) margin else h - margin - boxHeight
                paint.color = dark
                val rect = RectF(margin, y, margin + boxWidth, y + boxHeight)
                canvas.drawRoundRect(rect, u * .018f, u * .018f, paint)
                paint.color = accent
                canvas.drawRect(margin, y + u * .028f, margin + u * .012f, y + boxHeight - u * .028f, paint)
                text(scene.title, rect.centerX(), y + boxHeight * .46f, u * .056f, boxWidth * .90f, true, Color.WHITE)
                text(scene.subtitle, rect.centerX(), y + boxHeight * .77f, u * .030f, boxWidth * .90f, false, Color.rgb(194,194,201))
            }
        }
        return bitmap
    }

    /** Cap bitmap allocation regardless of video resolution; full-frame UV scaling is retained. */
    fun textureSize(width: Int, height: Int): Pair<Int, Int> {
        val factor = minOf(1f, 960f / maxOf(width, height).coerceAtLeast(1))
        return (width * factor).toInt().coerceIn(2, 960) to (height * factor).toInt().coerceIn(2, 960)
    }
}

/** Transition choice belongs to the destination scene; duration is bounded. */
internal enum class LiveTransition {
    CUT, FADE, SWIPE, DIP, STINGER;
    fun label(pt: Boolean) = when (this) {
        CUT -> if (pt) "Corte" else "Cut"
        FADE -> "Fade"
        SWIPE -> "Swipe"
        DIP -> if (pt) "Fade ao preto" else "Fade to black"
        STINGER -> if (pt) "Stinger personalizado" else "Custom stinger"
    }
    fun duration(ms: Int): Int = when(this) {
        CUT -> 0
        STINGER -> ms.coerceIn(300,3000)
        else -> ms.coerceIn(200,1500)
    }
    companion object {
        fun from(value: String?) = values().firstOrNull { it.name == value } ?: CUT
    }
}

/** Two persistent textures, interpolated on the GL thread. Android bitmaps use
 * premultiplied alpha. Blend each full composition (gameplay + artwork), then
 * interpolate between them. No repeated bitmap allocations during an animation. */
internal class LiveSceneFilter(
    private val captureLayout:()->StudioCaptureLayout={StudioCaptureLayout()},
    private val captureContentSize:()->Pair<Int,Int>={0 to 0},
    private val letterboxedInput:Boolean=false
) : BaseFilterRender() {
    private data class Change(val bitmap: Bitmap, val transition: LiveTransition, val duration: Int,
        val stinger: LiveStingerClip?,val applied: () -> Unit)
    private var pending: Change? = null
    private var closed = false
    private val textures = IntArray(3)
    private var activeStinger: LiveStingerClip? = null
    private var lastStingerFrame = -1
    private var stingerUniform = -1
    private var program = 0
    private var oldIndex = 0
    private var newIndex = 0
    private var started = 0L
    private var duration = 0
    private var mode = LiveTransition.CUT
    private var applied: (() -> Unit)? = null
    private var afterDraw: (() -> Unit)? = null
    private var pos = -1
    private var uv = -1
    private var base = -1
    private var previous = -1
    private var next = -1
    private var progressUniform = -1
    private var modeUniform = -1
    private var captureInputUniform=-1
    private var captureTargetUniform=-1
    private var captureCropUniform=-1
    private var captureRotationUniform=-1

    init {
        val vertices = floatArrayOf(-1f,-1f,0f,0f, 1f,-1f,1f,0f, -1f,1f,0f,1f, 1f,1f,1f,1f)
        squareVertex = ByteBuffer.allocateDirect(vertices.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        squareVertex.put(vertices).position(0)
    }

    @Synchronized fun submit(bitmap: Bitmap, transition: LiveTransition, durationMs: Int,
        stinger: LiveStingerClip? = null,applied: () -> Unit): Boolean {
        if (closed || (transition == LiveTransition.STINGER && stinger == null)) {
            bitmap.recycle(); stinger?.close(); return false
        }
        pending?.bitmap?.recycle()
        pending?.stinger?.close()
        pending = Change(bitmap, transition, transition.duration(durationMs), stinger,applied)
        return true
    }

    override fun initGlFilter(context: Context) {
        val vertex = """
            attribute vec2 aPos;
            attribute vec2 aUv;
            varying vec2 vUv;
            void main() { gl_Position = vec4(aPos, 0.0, 1.0); vUv = aUv; }
        """.trimIndent()
        val fragment = """
            precision mediump float;
            uniform sampler2D uBase;
            uniform sampler2D uOld;
            uniform sampler2D uNew;
            uniform sampler2D uStinger;
            uniform float uProgress;
            uniform int uMode;
            uniform vec4 uCaptureInput;
            uniform vec4 uCaptureTarget;
            uniform vec4 uCaptureCrop;
            uniform int uCaptureRotation;
            varying vec2 vUv;
            vec3 composite(vec4 overlay, vec3 video) {
                return overlay.rgb + video * (1.0 - overlay.a);
            }
            void main() {
                vec2 artUv = vec2(vUv.x, 1.0 - vUv.y);
                // Coordinates are top-left normalized; only the base screen is transformed.
                vec2 q = (artUv - uCaptureTarget.xy) / uCaptureTarget.zw;
                vec3 video = vec3(0.0);
                if (q.x >= 0.0 && q.x <= 1.0 && q.y >= 0.0 && q.y <= 1.0) {
                    q = uCaptureCrop.xy + q * uCaptureCrop.zw;
                    if (uCaptureRotation == 90) q = vec2(q.y, 1.0-q.x);
                    else if (uCaptureRotation == 180) q = vec2(1.0-q.x,1.0-q.y);
                    else if (uCaptureRotation == 270) q = vec2(1.0-q.y,q.x);
                    q = uCaptureInput.xy + q * uCaptureInput.zw;
                    video = texture2D(uBase, vec2(q.x,1.0-q.y)).rgb;
                }
                vec3 a = composite(texture2D(uOld, artUv), video);
                vec3 b = composite(texture2D(uNew, artUv), video);
                float p = clamp(uProgress, 0.0, 1.0);
                vec3 result = b;
                if (uMode == 1) result = mix(a, b, p);
                else if (uMode == 2) result = mix(a, b, step(vUv.x, p));
                else if (uMode == 3) result = p < 0.5 ? a * (1.0 - 2.0 * p) : b * (2.0 * p - 1.0);
                else if (uMode == 4) result = texture2D(uStinger,artUv).rgb;
                gl_FragColor = vec4(result, 1.0);
            }
        """.trimIndent()
        program = GlUtil.createProgram(vertex, fragment)
        check(program != 0) { "Scene shader unavailable" }
        pos = GLES20.glGetAttribLocation(program, "aPos")
        uv = GLES20.glGetAttribLocation(program, "aUv")
        base = GLES20.glGetUniformLocation(program, "uBase")
        previous = GLES20.glGetUniformLocation(program, "uOld")
        next = GLES20.glGetUniformLocation(program, "uNew")
        progressUniform = GLES20.glGetUniformLocation(program, "uProgress")
        modeUniform = GLES20.glGetUniformLocation(program, "uMode")
        captureInputUniform=GLES20.glGetUniformLocation(program,"uCaptureInput")
        captureTargetUniform=GLES20.glGetUniformLocation(program,"uCaptureTarget")
        captureCropUniform=GLES20.glGetUniformLocation(program,"uCaptureCrop")
        captureRotationUniform=GLES20.glGetUniformLocation(program,"uCaptureRotation")
        stingerUniform = GLES20.glGetUniformLocation(program,"uStinger")
        GLES20.glGenTextures(textures.size, textures, 0)
        val blank = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        try { textures.indices.forEach { upload(it, blank) } } finally { blank.recycle() }
    }

    private fun upload(index: Int, bitmap: Bitmap) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[index])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
    }

    @Synchronized override fun drawFilter() {
        val change = pending
        pending = null
        if (change != null && !closed) {
            oldIndex = newIndex
            newIndex = 1 - oldIndex
            try { upload(newIndex, change.bitmap) } finally { change.bitmap.recycle() }
            activeStinger?.close()
            activeStinger = change.stinger
            lastStingerFrame = -1
            mode = change.transition
            duration = change.duration
            started = SystemClock.elapsedRealtime()
            applied = change.applied
        }
        val progress = if (duration == 0) 1f else ((SystemClock.elapsedRealtime() - started).toFloat() / duration).coerceIn(0f, 1f)
        activeStinger?.let { clip ->
            if (progress < 1f) {
                val index = LiveStingerTiming.index(progress,clip.frames.size)
                if (index != lastStingerFrame) {
                    upload(2,clip.frames[index])
                    lastStingerFrame = index
                }
            }
        }
        GLES20.glUseProgram(program)
        squareVertex.position(0)
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, squareVertex)
        GLES20.glEnableVertexAttribArray(pos)
        squareVertex.position(2)
        GLES20.glVertexAttribPointer(uv, 2, GLES20.GL_FLOAT, false, 16, squareVertex)
        GLES20.glEnableVertexAttribArray(uv)
        GLES20.glUniform1i(base, 4)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE4)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, previousTexId)
        GLES20.glUniform1i(previous, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[oldIndex])
        GLES20.glUniform1i(next, 1)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[newIndex])
        GLES20.glUniform1i(stingerUniform,2)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,textures[2])
        GLES20.glUniform1f(progressUniform, progress)
        GLES20.glUniform1i(modeUniform, if (progress >= 1f) 0 else mode.ordinal)
        val content=captureContentSize()
        val plan=StudioFraming.capturePlan(getWidth(),getHeight(),content.first,content.second,captureLayout(),letterboxedInput)
        fun rectUniform(location:Int,r:StudioRect){GLES20.glUniform4f(location,r.x,r.y,r.w,r.h)}
        rectUniform(captureInputUniform,plan.input)
        rectUniform(captureTargetUniform,plan.target)
        rectUniform(captureCropUniform,plan.crop)
        GLES20.glUniform1i(captureRotationUniform,plan.rotation)
        if (progress >= 1f) {
            activeStinger?.close(); activeStinger = null
            afterDraw = applied
            applied = null
            duration = 0
        }
    }

    @Synchronized override fun draw() {
        super.draw()
        afterDraw?.invoke()
        afterDraw = null
    }

    @Synchronized fun closePending() {
        closed = true
        pending?.bitmap?.recycle()
        pending?.stinger?.close()
        activeStinger?.close(); activeStinger = null
        pending = null
        applied = null
        afterDraw = null
    }

    @Synchronized override fun release() {
        closePending()
        GLES20.glDeleteTextures(textures.size, textures, 0)
        GLES20.glDeleteProgram(program)
        program = 0
    }
}
