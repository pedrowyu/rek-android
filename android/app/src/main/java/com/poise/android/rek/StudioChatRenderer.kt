package com.poise.android.rek

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint

/** Render bounded public chat as plain text. No HTML, remote images or links.
 * Empty/disconnected chat is transparent in program output. */
internal object StudioChatRenderer {
    fun lines(snapshot:CompanionChatSnapshot,count:Int):List<String> =
        if(snapshot.status!="active") emptyList() else snapshot.messages.takeLast(count.coerceIn(1,12)).map {
            val author=it.author.take(80)
            val text=it.text.take(500)
            (if(author.isBlank()) text else "$author: $text")
                .filter { c -> !c.isISOControl() && c.code !in 0x202A..0x202E && c.code !in 0x2066..0x2069 }
        }

    fun draw(canvas:Canvas,rect:RectF,layer:StudioLayer,snapshot:CompanionChatSnapshot,preview:Boolean) {
        val alpha=(layer.opacity*2.55f).toInt().coerceIn(0,255)
        if(alpha==0 || rect.width()<2f || rect.height()<2f)return
        val messages=lines(snapshot,layer.chatLines)
        if(messages.isEmpty()&&!preview)return
        val rows=messages.ifEmpty { listOf("Chat · preview") }
        val padding=(rect.width()*.035f).coerceIn(2f,14f)
        val width=(rect.width()-2*padding).toInt().coerceAtLeast(1)
        val paint=TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color=Color.WHITE
            this.alpha=alpha
            textSize=(rect.width()*.052f).coerceIn(7f,26f)
            typeface=Typeface.create("sans-serif",Typeface.NORMAL)
        }
        val layouts=rows.map { row ->
            StaticLayout.Builder.obtain(row,0,row.length,paint,width).setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setIncludePad(false).setMaxLines(3).setEllipsize(android.text.TextUtils.TruncateAt.END).build()
        }
        val bg=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.BLACK;this.alpha=(alpha*.64f).toInt() }
        val save=canvas.save()
        try {
            canvas.clipRect(rect)
            var bottom=rect.bottom-padding
            for(layout in layouts.asReversed()) {
                val top=bottom-layout.height
                if(top<rect.top+padding)break
                canvas.drawRoundRect(rect.left,top-padding/2,rect.right,bottom+padding/2,padding,padding,bg)
                val lineSave=canvas.save()
                canvas.translate(rect.left+padding,top)
                layout.draw(canvas)
                canvas.restoreToCount(lineSave)
                bottom=top-padding*1.5f
            }
        } finally { canvas.restoreToCount(save) }
    }
}
