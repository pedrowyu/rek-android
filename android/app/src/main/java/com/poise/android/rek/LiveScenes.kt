package com.poise.android.rek

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.pedro.encoder.input.gl.render.filters.`object`.ImageObjectFilterRender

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
    val accent: String = "red"
) {
    fun sanitized(): LiveSceneSpec {
        fun clean(text: String, max: Int) = text.filterNot { it.isISOControl() }.trim().take(max)
        return if (kind == LiveSceneKind.GAMEPLAY) LiveSceneSpec(kind) else copy(
            title = clean(title, 48), subtitle = clean(subtitle, 80),
            accent = accent.takeIf { it in setOf("red", "white", "violet", "blue") } ?: "red")
    }
}

/** Same artwork is used for the editor preview and the actual encoded overlay.
 * It never contains a mandatory brand/watermark. */
internal object LiveSceneRenderer {
    fun render(spec: LiveSceneSpec, width: Int, height: Int): Bitmap {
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
            paint.color = accent
            val line = (u * .012f).coerceAtLeast(2f)
            canvas.drawRect(0f, 0f, w, line, paint)
            canvas.drawRect(w * .40f, h * .40f, w * .60f, h * .40f + line, paint)
            text(scene.title, w / 2, h * .52f, u * .083f, w * .87f, true, Color.WHITE)
            text(scene.subtitle, w / 2, h * .64f, u * .039f, w * .86f, false, Color.rgb(194,194,201))
        } else {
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

/** One long-lived GL filter. Only the render thread uploads images; coalesce queued
 * changes and recycle superseded textures, rather than accumulating filters per scene. */
internal class LiveSceneFilter : ImageObjectFilterRender() {
    private data class Change(val bitmap: Bitmap, val applied: () -> Unit)
    private var pending: Change? = Change(Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)) { }
    private var closed = false

    @Synchronized fun submit(bitmap: Bitmap, applied: () -> Unit): Boolean {
        if (closed) { bitmap.recycle(); return false }
        pending?.bitmap?.recycle()
        pending = Change(bitmap, applied)
        return true
    }

    @Synchronized override fun drawFilter() {
        val change = pending
        pending = null
        if (change != null) setImage(change.bitmap)
        // The library's TextureLoader recycles the uploaded bitmap.
        super.drawFilter()
        change?.applied?.invoke()
    }

    @Synchronized fun closePending() {
        closed = true
        pending?.bitmap?.recycle()
        pending = null
    }

    @Synchronized override fun release() {
        closePending()
        super.release()
    }
}
