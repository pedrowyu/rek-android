package com.poise.android.rek
import android.graphics.*
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan

internal object StudioChatRenderer {
    private fun clean(s:String)=s.filter{c->!c.isISOControl()&&c.code !in 0x202A..0x202E&&c.code !in 0x2066..0x2069}
    fun rows(snapshot:CompanionChatSnapshot,count:Int,style:StudioChatStyle):List<CompanionChatMessage> =
        if(snapshot.status!="active") emptyList() else snapshot.messages.filter{style.filter=="ALL"||it.platform==style.filter}.takeLast(count.coerceIn(1,12))
    private fun prefix(m:CompanionChatMessage,style:StudioChatStyle)=if(style.showAuthor&&m.author.isNotBlank())clean(m.author.take(80))+": " else ""
    fun lines(snapshot:CompanionChatSnapshot,count:Int):List<String> =
        rows(snapshot,count,StudioChatStyle()).map{prefix(it,StudioChatStyle())+clean(it.text.take(500))}
    private fun hasLogo(platform:String)=platform in setOf("Kick","Twitch","YouTube")
    /** Compact platform marks, drawn as vectors. Never render a platform-name prefix. */
    fun logo(canvas:Canvas,platform:String,x:Float,y:Float,size:Float,alpha:Int){
        if(!hasLogo(platform))return
        val saved=canvas.save()
        try{
            canvas.translate(x,y);canvas.scale(size/24f,size/24f)
            val p=Paint(Paint.ANTI_ALIAS_FLAG)
            fun color(c:Int){p.color=c;p.alpha=alpha}
            fun path(vararg xy:Float){val a=Path();a.moveTo(xy[0],xy[1]);for(i in 2 until xy.size step 2)a.lineTo(xy[i],xy[i+1]);a.close();canvas.drawPath(a,p)}
            when(platform){
                "YouTube"->{color(Color.rgb(255,0,0));canvas.drawRoundRect(0f,3.5f,24f,20.5f,4.5f,4.5f,p);color(Color.WHITE);path(9f,7f,17f,12f,9f,17f)}
                "Twitch"->{color(Color.rgb(145,70,255));path(3f,0f,24f,0f,24f,16f,18f,22f,13f,22f,9f,24f,9f,22f,3f,22f,0f,19f,0f,5f)
                    color(Color.WHITE);path(5f,3f,21f,3f,21f,15f,16f,20f,12f,20f,9f,22f,9f,18f,5f,18f)
                    color(Color.rgb(145,70,255));canvas.drawRect(11f,6f,13f,13f,p);canvas.drawRect(16f,6f,18f,13f,p)}
                "Kick"->{color(Color.rgb(83,252,24));path(2f,1f,10f,1f,10f,8f,14f,8f,14f,4f,18f,4f,18f,1f,22f,1f,22f,9f,18f,9f,18f,12f,14f,12f,14f,14f,18f,14f,18f,18f,22f,18f,22f,23f,14f,23f,14f,19f,10f,19f,10f,23f,2f,23f)}
            }
        }finally{canvas.restoreToCount(saved)}
    }
    fun draw(canvas:Canvas,rect:RectF,layer:StudioLayer,snapshot:CompanionChatSnapshot,preview:Boolean){
        val alpha=(layer.opacity*2.55f).toInt().coerceIn(0,255)
        if(alpha==0||rect.width()<2f||rect.height()<2f)return
        val style=layer.chatStyle
        val messages=rows(snapshot,layer.chatLines,style)
        if(messages.isEmpty()&&!preview)return
        val sample=if(style.filter=="ALL")"YouTube" else style.filter
        val items=messages.ifEmpty{listOf(CompanionChatMessage("REK","Chat preview",platform=sample))}
        val padding=(rect.width()*.035f).coerceIn(2f,14f)
        val radius=rect.width()*style.preset.radius
        fun color(s:String,fallback:Int)=runCatching{Color.parseColor(s)}.getOrDefault(fallback)
        val paint=TextPaint(Paint.ANTI_ALIAS_FLAG).apply{
            color=color(style.foreground,Color.WHITE);this.alpha=alpha
            textSize=(rect.width()*.052f*style.fontScale).coerceIn(7f,36f);typeface=Typeface.create("sans-serif",Typeface.NORMAL)
        }
        val iconSize=paint.textSize*1.15f
        val bg=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=color(style.background,Color.BLACK);this.alpha=(alpha*style.backgroundOpacity/100f).toInt().coerceIn(0,255)}
        val save=canvas.save()
        try{
            canvas.clipRect(rect)
            var bottom=rect.bottom-padding
            for(m in items.asReversed()){
                val icon=style.showPlatform&&hasLogo(m.platform)
                val indent=if(icon)iconSize+padding else 0f
                val width=(rect.width()-2*padding-indent).toInt().coerceAtLeast(1)
                val pre=prefix(m,style)
                val text=SpannableString(pre+clean(m.text.take(500)))
                if(pre.isNotEmpty()){
                    text.setSpan(ForegroundColorSpan((color(style.accent,Color.WHITE) and 0xffffff) or (alpha shl 24)),0,pre.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    text.setSpan(StyleSpan(Typeface.BOLD),0,pre.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                val layout=StaticLayout.Builder.obtain(text,0,text.length,paint,width).setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setIncludePad(false).setMaxLines(3).setEllipsize(android.text.TextUtils.TruncateAt.END).build()
                val top=bottom-maxOf(layout.height.toFloat(),if(icon)iconSize else 0f)
                if(top<rect.top+padding)break
                canvas.drawRoundRect(rect.left,top-padding/2,rect.right,bottom+padding/2,radius,radius,bg)
                if(icon)logo(canvas,m.platform,rect.left+padding,top,iconSize,alpha)
                val lineSave=canvas.save();canvas.translate(rect.left+padding+indent,top);layout.draw(canvas);canvas.restoreToCount(lineSave)
                bottom=top-padding*1.5f
            }
        }finally{canvas.restoreToCount(save)}
    }
}
