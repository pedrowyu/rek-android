package com.poise.android.rek

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLUtils
import com.pedro.encoder.input.gl.render.filters.BaseFilterRender
import com.pedro.encoder.utils.gl.GlUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Shared live video layer: widget today, other video/avatar sources later. */
internal data class LiveLayerPlacement(
    val x: Float = 100f, val y: Float = 0f, val size: Float = 40f,
    val opacity: Float = 100f, val keyGreen: Boolean = false
) {
    fun sanitized(): LiveLayerPlacement {
        fun bound(v: Float, lo: Float, hi: Float, fallback: Float) =
            v.takeIf { it.isFinite() }?.coerceIn(lo, hi) ?: fallback
        return copy(x = bound(x, 0f, 100f, 100f), y = bound(y, 0f, 100f, 0f),
            size = bound(size, 10f, 100f, 40f), opacity = bound(opacity, 0f, 100f, 100f))
    }
}

/** Latest-frame-only queue. Texture and compositing are confined to the GL thread.
 * A generation prevents stale frames after hiding/restarting the browser. */
internal class LiveVisualLayer(private val preserveAlpha: Boolean = false) : BaseFilterRender() {
    private data class Pending(val bitmap: Bitmap, val generation: Long)
    private var pending: Pending? = null
    private var studioBitmap: Bitmap? = null
    private var keyedBitmap: Bitmap? = null
    private var studioComposed = false
    private var closed = false
    private var visible = false
    private var generation = 0L
    private var uploadedGeneration = -1L
    private var placement = LiveLayerPlacement()
    private var sourceWidth = 1
    private var sourceHeight = 1
    private var texture = IntArray(1)
    private var program = 0
    private var pos = -1
    private var uv = -1
    private var base = -1
    private var layer = -1
    private var rect = -1
    private var opacity = -1
    private var green = -1
    private var shown = -1
    private var alphaMode = -1

    init {
        val vertices = floatArrayOf(-1f,-1f,0f,0f, 1f,-1f,1f,0f, -1f,1f,0f,1f, 1f,1f,1f,1f)
        squareVertex = ByteBuffer.allocateDirect(vertices.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        squareVertex.put(vertices).position(0)
    }

    @Synchronized fun begin(layout: LiveLayerPlacement): Long {
        generation++
        clearStudioBitmap()
        pending?.bitmap?.recycle()
        pending = null
        visible = !closed
        placement = layout.sanitized()
        return generation
    }

    @Synchronized fun setPlacement(layout: LiveLayerPlacement) {
        if (!closed) {
            if (placement.keyGreen != layout.keyGreen) { keyedBitmap?.recycle(); keyedBitmap = null }
            placement = layout.sanitized()
        }
    }

    @Synchronized fun hide() {
        generation++
        visible = false
        clearStudioBitmap()
        pending?.bitmap?.recycle()
        pending = null
    }

    @Synchronized fun submit(bitmap: Bitmap, id: Long) {
        if (closed || !visible || id != generation) { bitmap.recycle(); return }
        pending?.bitmap?.recycle()
        pending = Pending(bitmap, id)
    }

    @Synchronized fun hasFrame(id: Long): Boolean = visible && uploadedGeneration == id

    private fun clearStudioBitmap() {
        studioBitmap?.recycle(); studioBitmap = null
        keyedBitmap?.recycle(); keyedBitmap = null
    }

    /** Feed the exact same captured frames to the ordered compositor. The legacy GL
     * filter remains installed to retain its upload/ready lifecycle, but can be bypassed. */
    @Synchronized fun setStudioComposition(active: Boolean) { studioComposed = active }

    @Synchronized fun drawStudioFrame(canvas: android.graphics.Canvas, box: android.graphics.RectF, alpha: Int): Boolean {
        if (closed || !visible || uploadedGeneration != generation) return false
        val frame = studioBitmap ?: return false
        val image = if (!preserveAlpha && placement.keyGreen) {
            keyedBitmap ?: run {
                val pixels = IntArray(frame.width * frame.height)
                frame.getPixels(pixels,0,frame.width,0,0,frame.width,frame.height)
                for (i in pixels.indices) {
                    val v = pixels[i]
                    val r = android.graphics.Color.red(v)
                    val g = android.graphics.Color.green(v)
                    val b = android.graphics.Color.blue(v)
                    val t = (((g - maxOf(r,b))/255f - .14f)/.24f).coerceIn(0f,1f)
                    val a = (255f*(1f-t*t*(3f-2f*t))).toInt()
                    pixels[i] = android.graphics.Color.argb(a,r,g,b)
                }
                Bitmap.createBitmap(pixels,frame.width,frame.height,Bitmap.Config.ARGB_8888).also { keyedBitmap=it }
            }
        } else frame
        val scale = minOf(box.width()/image.width,box.height()/image.height)
        val w = image.width*scale
        val h = image.height*scale
        val target = android.graphics.RectF(box.centerX()-w/2,box.centerY()-h/2,box.centerX()+w/2,box.centerY()+h/2)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG).apply {
            this.alpha = alpha.coerceIn(0,255)
        }
        canvas.drawBitmap(image,null,target,paint)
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
            uniform sampler2D uLayer;
            uniform vec4 uRect;
            uniform float uOpacity;
            uniform float uGreen;
            uniform float uShown;
            uniform float uAlphaMode;
            varying vec2 vUv;
            void main() {
                vec3 result = texture2D(uBase, vUv).rgb;
                vec2 topUv = vec2(vUv.x, 1.0-vUv.y);
                vec2 p = (topUv-uRect.xy)/uRect.zw;
                if (uShown > 0.5 && p.x >= 0.0 && p.x <= 1.0 && p.y >= 0.0 && p.y <= 1.0) {
                    vec4 widget = texture2D(uLayer,p);
                    if (uAlphaMode > 0.5) {
                        // Android ARGB bitmaps are premultiplied; do not multiply twice.
                        result = widget.rgb*uOpacity + result*(1.0-widget.a*uOpacity);
                    } else {
                        float alpha = uOpacity;
                        if (uGreen > 0.5) {
                            float excess = widget.g-max(widget.r,widget.b);
                            alpha *= 1.0-smoothstep(0.14,0.38,excess);
                        }
                        result = mix(result,widget.rgb,alpha);
                    }
                }
                gl_FragColor = vec4(result,1.0);
            }
        """.trimIndent()
        program = GlUtil.createProgram(vertex, fragment)
        check(program != 0)
        pos = GLES20.glGetAttribLocation(program,"aPos")
        uv = GLES20.glGetAttribLocation(program,"aUv")
        base = GLES20.glGetUniformLocation(program,"uBase")
        layer = GLES20.glGetUniformLocation(program,"uLayer")
        rect = GLES20.glGetUniformLocation(program,"uRect")
        opacity = GLES20.glGetUniformLocation(program,"uOpacity")
        green = GLES20.glGetUniformLocation(program,"uGreen")
        shown = GLES20.glGetUniformLocation(program,"uShown")
        alphaMode = GLES20.glGetUniformLocation(program,"uAlphaMode")
        GLES20.glGenTextures(1, texture, 0)
        val blank = Bitmap.createBitmap(1,1,Bitmap.Config.ARGB_8888)
        try { upload(blank) } finally { blank.recycle() }
    }

    private fun upload(bitmap: Bitmap) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D,0,bitmap,0)
    }

    @Synchronized override fun drawFilter() {
        val frame = pending
        pending = null
        if (frame != null) {
            try {
                if (!closed && visible && frame.generation == generation) {
                    sourceWidth = frame.bitmap.width
                    sourceHeight = frame.bitmap.height
                    upload(frame.bitmap)
                    uploadedGeneration = frame.generation
                    clearStudioBitmap()
                    studioBitmap = frame.bitmap
                }
            } finally { if (studioBitmap !== frame.bitmap) frame.bitmap.recycle() }
        }
        val w = getWidth().coerceAtLeast(1).toFloat()
        val h = getHeight().coerceAtLeast(1).toFloat()
        val bounds = LiveImagePlacement.bounds(w,h,sourceWidth.toFloat(),sourceHeight.toFloat(),
            placement.x,placement.y,placement.size)
        GLES20.glUseProgram(program)
        squareVertex.position(0)
        GLES20.glVertexAttribPointer(pos,2,GLES20.GL_FLOAT,false,16,squareVertex)
        GLES20.glEnableVertexAttribArray(pos)
        squareVertex.position(2)
        GLES20.glVertexAttribPointer(uv,2,GLES20.GL_FLOAT,false,16,squareVertex)
        GLES20.glEnableVertexAttribArray(uv)
        GLES20.glUniform1i(base,4)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE4)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,previousTexId)
        GLES20.glUniform1i(layer,0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,texture[0])
        GLES20.glUniform4f(rect,bounds[0]/w,bounds[1]/h,(bounds[2]-bounds[0])/w,(bounds[3]-bounds[1])/h)
        GLES20.glUniform1f(opacity,placement.opacity/100f)
        GLES20.glUniform1f(green,if (placement.keyGreen) 1f else 0f)
        GLES20.glUniform1f(shown,if (!studioComposed && visible && uploadedGeneration == generation) 1f else 0f)
        GLES20.glUniform1f(alphaMode,if (preserveAlpha) 1f else 0f)
    }

    @Synchronized fun closePending() {
        hide()
        closed = true
    }

    @Synchronized override fun release() {
        closePending()
        GLES20.glDeleteTextures(1,texture,0)
        GLES20.glDeleteProgram(program)
        program = 0
    }
}
