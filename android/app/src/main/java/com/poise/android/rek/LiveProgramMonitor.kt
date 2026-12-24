package com.poise.android.rek

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.pedro.encoder.input.gl.render.filters.BaseFilterRender
import com.pedro.encoder.utils.gl.GlUtil
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Local program frames exist only while a visible Studio screen subscribes.
 * A generation token prevents a retiring GL worker publishing into a new session. */
internal object StudioProgramPreview {
    private val lock=Any()
    private val frames=MutableStateFlow<Bitmap?>(null)
    val state=frames.asStateFlow()
    private var subscribers=0
    private var foreground=false
    private var generation=0L
    fun setForeground(visible:Boolean){synchronized(lock){foreground=visible;if(!visible)frames.value=null}}
    fun attach():Long=synchronized(lock){frames.value=null;++generation}
    fun subscribe(){synchronized(lock){subscribers++}}
    fun unsubscribe(){synchronized(lock){subscribers=(subscribers-1).coerceAtLeast(0);if(subscribers==0)frames.value=null}}
    fun needsFrame(token:Long):Boolean=synchronized(lock){token==generation&&subscribers>0&&foreground}
    fun offer(token:Long,frame:Bitmap):Boolean=synchronized(lock){
        if(token!=generation||subscribers==0||!foreground)false else {frames.value=frame;true}
    }
    fun detach(token:Long){synchronized(lock){if(token==generation){generation++;frames.value=null}}}
}

/** Final pass-through filter. Read a small render of the preceding, composited
 * texture only on demand; restore the encoder's framebuffer and viewport.
 * One pending CPU encode; no full-size readback, no second screen capture. */
internal class LiveProgramMonitor(host: CompanionHost? = null) : BaseFilterRender() {
    @Volatile private var companion=host
    private val localToken=StudioProgramPreview.attach()
    private fun needsFrame()=StudioProgramPreview.needsFrame(localToken)||companion?.needsProgram()==true
    private val stopped = AtomicBoolean(false)
    private val encoding = AtomicBoolean(false)
    private val worker = HandlerThread("REK program preview").also { it.start() }
    private val handler = Handler(worker.looper)
    private var program = 0
    private var aPos = -1
    private var aUv = -1
    private var uBase = -1
    private val fbo = IntArray(1)
    private val texture = IntArray(1)
    private var w = 0
    private var h = 0
    private var lastRead = 0L
    private var failed = false
    private var pixels: ByteBuffer? = null

    init {
        val vertices = floatArrayOf(-1f,-1f,0f,0f, 1f,-1f,1f,0f, -1f,1f,0f,1f, 1f,1f,1f,1f)
        squareVertex = ByteBuffer.allocateDirect(vertices.size*4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        squareVertex.put(vertices).position(0)
    }

    override fun initGlFilter(context: Context) {
        program = GlUtil.createProgram(
            "attribute vec2 aPos; attribute vec2 aUv; varying vec2 vUv; void main(){gl_Position=vec4(aPos,0.0,1.0); vUv=aUv;}",
            "precision mediump float; uniform sampler2D uBase; varying vec2 vUv; void main(){gl_FragColor=texture2D(uBase,vUv);}")
        check(program != 0)
        aPos = GLES20.glGetAttribLocation(program,"aPos")
        aUv = GLES20.glGetAttribLocation(program,"aUv")
        uBase = GLES20.glGetUniformLocation(program,"uBase")
    }

    private fun bindInput() {
        GLES20.glUseProgram(program)
        squareVertex.position(0)
        GLES20.glVertexAttribPointer(aPos,2,GLES20.GL_FLOAT,false,16,squareVertex)
        GLES20.glEnableVertexAttribArray(aPos)
        squareVertex.position(2)
        GLES20.glVertexAttribPointer(aUv,2,GLES20.GL_FLOAT,false,16,squareVertex)
        GLES20.glEnableVertexAttribArray(aUv)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,previousTexId)
        GLES20.glUniform1i(uBase,0)
    }

    private fun allocate(): Boolean {
        if (fbo[0] != 0) return !failed
        val width = getWidth().coerceAtLeast(1)
        val height = getHeight().coerceAtLeast(1)
        val ratio = minOf(1f,320f/maxOf(width,height))
        w = (width*ratio).roundToInt().coerceAtLeast(1)
        h = (height*ratio).roundToInt().coerceAtLeast(1)
        GLES20.glGenTextures(1,texture,0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,texture[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D,0,GLES20.GL_RGBA,w,h,0,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,null)
        GLES20.glGenFramebuffers(1,fbo,0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,fbo[0])
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER,GLES20.GL_COLOR_ATTACHMENT0,GLES20.GL_TEXTURE_2D,texture[0],0)
        failed = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE
        if (!failed) pixels = ByteBuffer.allocateDirect(w*h*4)
        return !failed
    }

    override fun drawFilter() {
        val now = SystemClock.elapsedRealtime()
        if (!stopped.get() && !failed && now-lastRead >= (if(StudioProgramPreview.needsFrame(localToken))200L else 333L) && needsFrame() && encoding.compareAndSet(false,true)) {
            lastRead = now
            val previous = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING,previous,0)
            try {
                if (allocate()) {
                    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,fbo[0])
                    GLES20.glViewport(0,0,w,h)
                    bindInput()
                    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4)
                    val data = checkNotNull(pixels)
                    data.position(0)
                    GLES20.glReadPixels(0,0,w,h,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,data)
                    data.position(0)
                    val bytes = ByteArray(w*h*4)
                    data.get(bytes)
                    val width = w; val height = h
                    if (!handler.post { encode(bytes,width,height) }) encoding.set(false)
                } else encoding.set(false)
            } catch (_: Exception) { failed = true; encoding.set(false) }
            finally {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,previous[0])
                GLES20.glViewport(0,0,getWidth(),getHeight())
            }
        }
        // BaseFilterRender draws the ordinary full-size pass-through immediately after this.
        bindInput()
    }

    private fun encode(bytes: ByteArray,width: Int,height: Int) {
        var bitmap: Bitmap? = null
        try {
            if (stopped.get() || !needsFrame()) return
            val argb = IntArray(width*height)
            for (y in 0 until height) for (x in 0 until width) {
                val i = ((height-1-y)*width+x)*4
                argb[y*width+x] = (0xff shl 24) or ((bytes[i].toInt() and 255) shl 16) or
                    ((bytes[i+1].toInt() and 255) shl 8) or (bytes[i+2].toInt() and 255)
            }
            val image = Bitmap.createBitmap(argb,width,height,Bitmap.Config.ARGB_8888)
            bitmap = image
            val target=companion
            if(target?.needsProgram()==true && !stopped.get()) {
                val output=ByteArrayOutputStream()
                if(image.compress(Bitmap.CompressFormat.JPEG,55,output)&&!stopped.get()&&companion===target)target.offerProgram(output.toByteArray())
            }
            // A published bitmap is immutable and owned by Compose/GC, never recycle it.
            if(!stopped.get()&&StudioProgramPreview.offer(localToken,image))bitmap=null
        } catch (_: Exception) { /* preview failure must not end the stream */ }
        finally { bitmap?.recycle(); encoding.set(false) }
    }

    fun stopCompanion(){val host=companion;companion=null;host?.setProgramEnabled(false)}

    fun stopPreview() {
        if (stopped.compareAndSet(false,true)) {
            stopCompanion()
            StudioProgramPreview.detach(localToken)
            handler.removeCallbacksAndMessages(null)
            worker.quitSafely()
        }
    }

    override fun release() {
        stopPreview()
        GLES20.glDeleteFramebuffers(1,fbo,0)
        GLES20.glDeleteTextures(1,texture,0)
        GLES20.glDeleteProgram(program)
        program = 0
    }
}
