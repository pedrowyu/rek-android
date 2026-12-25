package com.poise.android.rek

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import org.json.JSONObject

internal enum class StudioScaleMode {
    FIT,FILL,STRETCH;
    fun label(t:(String,String)->String)=when(this){
        FIT->t("Ajustar · manter proporção","Fit · preserve aspect")
        FILL->t("Preencher · recortar","Fill · crop")
        STRETCH->t("Esticar · livre","Stretch · free")
    }
    companion object {
        fun from(value:String?)=values().firstOrNull{it.name==value}?:FIT
    }
}

internal data class StudioCaptureLayout(
    val rect:StudioRect=StudioRect(0f,0f,1f,1f),
    val mode:StudioScaleMode=StudioScaleMode.FIT,
    val rotation:Int=0
) {
    fun sanitized()=copy(rect=rect.sanitized(),rotation=rotation.takeIf{it in setOf(0,90,180,270)}?:0)
    fun encode():String {
        val c=sanitized()
        return JSONObject().put("x",c.rect.x.toDouble()).put("y",c.rect.y.toDouble())
            .put("w",c.rect.w.toDouble()).put("h",c.rect.h.toDouble())
            .put("mode",c.mode.name).put("rotation",c.rotation).toString()
    }
    companion object {
        fun read(raw:String?):StudioCaptureLayout=runCatching {
            val j=JSONObject(raw?:return StudioCaptureLayout())
            StudioCaptureLayout(StudioRect(j.optDouble("x",0.0).toFloat(),j.optDouble("y",0.0).toFloat(),
                j.optDouble("w",1.0).toFloat(),j.optDouble("h",1.0).toFloat()),StudioScaleMode.from(j.optString("mode")),j.optInt("rotation",0)).sanitized()
        }.getOrDefault(StudioCaptureLayout())
    }
}

internal data class StudioCapturePlan(val input:StudioRect,val target:StudioRect,val crop:StudioRect,val rotation:Int)

internal object StudioFraming {
    val full=StudioRect(0f,0f,1f,1f)
    private fun aspect(w:Int,h:Int)=(w.coerceAtLeast(1).toFloat()/h.coerceAtLeast(1)).coerceIn(.05f,20f)
    private fun fit(box:StudioRect,canvasAspect:Float,contentAspect:Float):StudioRect {
        val ratio=box.w*canvasAspect/box.h
        val w=if(contentAspect<ratio)box.w*contentAspect/ratio else box.w
        val h=if(contentAspect>ratio)box.h*ratio/contentAspect else box.h
        return StudioRect(box.x+(box.w-w)/2f,box.y+(box.h-h)/2f,w,h)
    }
    /** Android 12L+ centers aspect-fitted captured content inside its fixed virtual display.
     * Remove those padding bands before applying the user's own Fit/Fill/Stretch.
     * Output resolution and source layout are separate; all coordinates are top-left normalized.
     */
    fun capturePlan(width:Int,height:Int,contentWidth:Int,contentHeight:Int,layout:StudioCaptureLayout,letterboxed:Boolean):StudioCapturePlan {
        val canvas=aspect(width,height)
        val content=if(contentWidth>0&&contentHeight>0)aspect(contentWidth,contentHeight) else canvas
        val c=layout.sanitized()
        val rotated=if(c.rotation==90||c.rotation==270)1f/content else content
        val input=if(letterboxed)fit(full,canvas,content) else full
        val target=if(c.mode==StudioScaleMode.FIT)fit(c.rect,canvas,rotated) else c.rect
        val targetAspect=c.rect.w*canvas/c.rect.h
        val crop=if(c.mode==StudioScaleMode.FILL) {
            val w=if(rotated>targetAspect)targetAspect/rotated else 1f
            val h=if(rotated<targetAspect)rotated/targetAspect else 1f
            StudioRect((1f-w)/2f,(1f-h)/2f,w,h)
        }else full
        return StudioCapturePlan(input,target,crop,c.rotation)
    }
    /** Same fitting policy for local media, animated models, cameras and Web frames.
     * Clip cover mode to its layer bounds so cropping never affects neighbors.
     */
    fun drawBitmap(canvas:Canvas,image:Bitmap,box:RectF,paint:Paint,mode:StudioScaleMode){
        if(box.width()<=0f||box.height()<=0f)return
        if(mode==StudioScaleMode.STRETCH){canvas.drawBitmap(image,null,box,paint);return}
        val sx=box.width()/image.width
        val sy=box.height()/image.height
        val scale=if(mode==StudioScaleMode.FILL)maxOf(sx,sy) else minOf(sx,sy)
        val w=image.width*scale;val h=image.height*scale
        val target=RectF(box.centerX()-w/2f,box.centerY()-h/2f,box.centerX()+w/2f,box.centerY()+h/2f)
        val saved=canvas.save()
        try{canvas.clipRect(box);canvas.drawBitmap(image,null,target,paint)}finally{canvas.restoreToCount(saved)}
    }
}
