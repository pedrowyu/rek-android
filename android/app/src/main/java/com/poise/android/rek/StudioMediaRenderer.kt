package com.poise.android.rek

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlin.math.min

/** Each imported asset is bounded and copied privately; no storage-wide access. */
internal object StudioMediaImport {
    fun import(context: Context, uri: Uri): StudioLayer {
        require(uri.scheme == "content")
        val mime = context.contentResolver.getType(uri).orEmpty().lowercase()
        val kind = when {
            mime == "image/gif" -> StudioMediaKind.GIF
            mime.startsWith("image/") -> StudioMediaKind.PHOTO
            mime.startsWith("video/") -> StudioMediaKind.VIDEO
            else -> error("Unsupported media")
        }
        val id = studioId()
        val target = StudioProjects.asset(context,id,kind)
        try {
            if (kind == StudioMediaKind.PHOTO) LiveSceneAssets.importTo(context,target,uri)
            else {
                val limit = if (kind == StudioMediaKind.GIF) 16L*1024*1024 else 128L*1024*1024
                checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(16384)
                        var total = 0L
                        while (true) {
                            check(!Thread.currentThread().isInterrupted)
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            require(total <= limit) { "Media too large" }
                            output.write(buffer,0,n)
                        }
                        require(total > 0)
                    }
                }
                if (kind == StudioMediaKind.GIF) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(target.path,bounds)
                    require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong()*bounds.outHeight <= 4_000_000L)
                    checkNotNull(Movie.decodeFile(target.path))
                } else MediaMetadataRetriever().use { video ->
                    video.setDataSource(target.path)
                    val w = video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    val h = video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    val duration = video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    require(w > 0 && h > 0 && w.toLong()*h <= 16_777_216L && duration > 0)
                    checkNotNull(video.getScaledFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,160,160)).recycle()
                }
            }
            return StudioLayer(source=StudioSource.MEDIA,name=when(kind) { StudioMediaKind.PHOTO -> "Foto"; StudioMediaKind.GIF -> "GIF"; StudioMediaKind.VIDEO -> "Vídeo" },value=id,mediaKind=kind)
        } catch(e: Exception) { target.delete(); throw e }
    }
}

/** One private renderer per preview or live scene, with bounded frame sizes.
 * Video/GIF are visual sources, looped and silent; no playback is sent to Android audio.
 */
internal class StudioMediaRenderer(private val context: Context, private val scene: StudioScene): AutoCloseable {
    private val photos = mutableMapOf<String,Bitmap>()
    private val gifs = mutableMapOf<String,Movie>()
    private val videos = mutableMapOf<String,MediaMetadataRetriever>()
    private val qrs = mutableMapOf<String,Bitmap>()
    val animated = scene.layers.any { it.visible && it.source == StudioSource.MEDIA && it.mediaKind in listOf(StudioMediaKind.GIF,StudioMediaKind.VIDEO) }

    private fun qr(value: String): Bitmap? {
        if (value.isBlank()) return null
        return qrs.getOrPut(value) {
            val m = QRCodeWriter().encode(value.take(500),BarcodeFormat.QR_CODE,512,512)
            Bitmap.createBitmap(512,512,Bitmap.Config.ARGB_8888).apply {
                val pixels = IntArray(512*512) { i -> if (m[i%512,i/512]) Color.BLACK else Color.WHITE }
                setPixels(pixels,0,512,0,0,512,512)
            }
        }
    }
    private fun media(layer: StudioLayer, elapsed: Long): Pair<Bitmap,Boolean>? {
        val kind = layer.mediaKind ?: return null
        val f = StudioProjects.asset(context,layer.value,kind)
        return when (kind) {
            StudioMediaKind.PHOTO -> photos.getOrPut(layer.value) { checkNotNull(BitmapFactory.decodeFile(f.path)) } to false
            StudioMediaKind.GIF -> {
                val movie = gifs.getOrPut(layer.value) { checkNotNull(Movie.decodeFile(f.path)) }
                val scale = min(1f,640f/maxOf(movie.width(),movie.height()).coerceAtLeast(1))
                val b = Bitmap.createBitmap((movie.width()*scale).toInt().coerceAtLeast(1),(movie.height()*scale).toInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
                movie.setTime((elapsed % movie.duration().coerceAtLeast(1)).toInt())
                val canvas = Canvas(b); canvas.scale(scale,scale); movie.draw(canvas,0f,0f)
                b to true
            }
            StudioMediaKind.VIDEO -> {
                val video = videos.getOrPut(layer.value) {
                    MediaMetadataRetriever().apply {
                        try { setDataSource(f.path) } catch(e: Exception) { release(); throw e }
                    }
                }
                val duration = video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceAtLeast(1L) ?: 1L
                val w = video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()?.coerceAtLeast(1) ?: 640
                val h = video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()?.coerceAtLeast(1) ?: 360
                val scale = min(1f,640f/maxOf(w,h))
                val frame = video.getScaledFrameAtTime((elapsed%duration)*1000,MediaMetadataRetriever.OPTION_CLOSEST,
                    (w*scale).toInt().coerceAtLeast(1),(h*scale).toInt().coerceAtLeast(1))
                frame?.let { it to true }
            }
        }
    }
    fun render(width: Int,height: Int,elapsed: Long): Bitmap {
        val bitmap = Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            for (layer in scene.layers) {
                if (!layer.visible || layer.opacity <= 0f) continue
                val r = layer.rect.sanitized()
                val rect = RectF(r.x*width,r.y*height,(r.x+r.w)*width,(r.y+r.h)*height)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = (layer.opacity*2.55f).toInt().coerceIn(0,255) }
                when (layer.source) {
                    StudioSource.TEXT -> {
                        paint.color = Color.WHITE
                        paint.alpha = (layer.opacity*2.55f).toInt().coerceIn(0,255)
                        paint.typeface = Typeface.create("sans-serif",Typeface.BOLD)
                        paint.textAlign = Paint.Align.CENTER
                        paint.textSize = rect.height()*.7f
                        val measured = paint.measureText(layer.value)
                        if (measured > rect.width()) paint.textSize *= rect.width()/measured
                        canvas.drawText(layer.value,rect.centerX(),rect.centerY()-(paint.ascent()+paint.descent())/2f,paint)
                    }
                    StudioSource.QR,StudioSource.MEDIA -> {
                        val pair = if (layer.source == StudioSource.QR) qr(layer.value)?.let { it to false } else media(layer,elapsed)
                        if (pair != null) {
                            val (image,temporary) = pair
                            try {
                                val scale = min(rect.width()/image.width,rect.height()/image.height)
                                val w = image.width*scale; val h = image.height*scale
                                canvas.drawBitmap(image,null,RectF(rect.centerX()-w/2,rect.centerY()-h/2,rect.centerX()+w/2,rect.centerY()+h/2),paint)
                            } finally { if (temporary) image.recycle() }
                        }
                    }
                }
            }
            return bitmap
        } catch(e: Exception) { bitmap.recycle(); throw e }
    }
    override fun close() {
        photos.values.forEach { it.recycle() }; qrs.values.forEach { it.recycle() }
        videos.values.forEach { runCatching { it.release() } }
        photos.clear(); qrs.clear(); videos.clear(); gifs.clear()
    }
}
