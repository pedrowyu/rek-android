package com.poise.android.rek

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.AtomicFile
import java.io.File
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.ByteArrayOutputStream
import kotlin.math.ceil

internal object LiveStingerTiming {
    fun frameCount(durationMs: Int): Int {
        require(durationMs in 300..3000)
        return ceil(durationMs*12/1000.0).toInt().coerceIn(4,36)
    }
    fun index(progress: Float,count: Int): Int {
        require(count in 1..36)
        return (progress.coerceIn(0f,1f)*count).toInt().coerceIn(0,count-1)
    }
}
internal class LiveStingerClip(val durationMs: Int,val frames: List<Bitmap>) : AutoCloseable {
    override fun close() { frames.forEach { if (!it.isRecycled) it.recycle() } }
}

/** One private, preprocessed, silent opaque stinger per destination scene.
 * Import user-selected video before the live; no second decoder during playback. */
internal object LiveStingerAssets {
    private const val MAX_VIDEO = 20L*1024*1024
    private const val MAX_FRAME = 512*1024
    private const val MAGIC = 0x524B5331
    private fun asset(context: Context,kind: LiveSceneKind) = AtomicFile(
        File(File(context.noBackupFilesDir,"live_stingers").apply { mkdirs() },kind.name+".frames"))
    private fun studioAsset(context: Context,sceneId: String):AtomicFile {
        require(validStudioId(sceneId))
        return AtomicFile(File(File(context.noBackupFilesDir,"studio_stingers").apply { mkdirs() },sceneId+".frames"))
    }
    fun exists(context: Context,kind: LiveSceneKind) = asset(context,kind).baseFile.isFile
    fun remove(context: Context,kind: LiveSceneKind) = asset(context,kind).delete()
    fun studioExists(context: Context,sceneId:String)=studioAsset(context,sceneId).baseFile.isFile
    fun studioRemove(context: Context,sceneId:String)=studioAsset(context,sceneId).delete()
    fun importStudioVideo(context: Context,sceneId:String,uri:Uri)=importTo(context,studioAsset(context,sceneId),uri)
    fun importVideo(context: Context,kind: LiveSceneKind,uri: Uri)=importTo(context,asset(context,kind),uri)

    private fun importTo(context: Context,file:AtomicFile,uri: Uri) {
        require(uri.scheme == "content")
        val temp = File.createTempFile("rek_stinger_",".video",context.cacheDir)
        try {
            checkNotNull(context.contentResolver.openInputStream(uri)).use { source ->
                temp.outputStream().use { out ->
                    val buf = ByteArray(8192); var total = 0L
                    while (true) {
                        val n = source.read(buf); if (n < 0) break
                        total += n; require(total <= MAX_VIDEO); out.write(buf,0,n)
                    }
                    require(total > 0)
                }
            }
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(temp.absolutePath)
                val duration = checkNotNull(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toIntOrNull())
                val n = LiveStingerTiming.frameCount(duration)
                val width = checkNotNull(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull())
                val height = checkNotNull(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull())
                require(width in 1..3840 && height in 1..3840 && width.toLong()*height <= 9_000_000)
                val factor = minOf(1f,480f/maxOf(width,height))
                val w = (width*factor).toInt().coerceAtLeast(2)
                val h = (height*factor).toInt().coerceAtLeast(2)
                val output = file.startWrite()
                try {
                    val data = DataOutputStream(output)
                    data.writeInt(MAGIC); data.writeInt(duration); data.writeInt(n)
                    repeat(n) { i ->
                        if(Thread.currentThread().isInterrupted)throw InterruptedException()
                        val timeUs = (duration.toLong()*1000*i/n).coerceAtMost(duration.toLong()*1000-1)
                        val bitmap = checkNotNull(r.getScaledFrameAtTime(timeUs,MediaMetadataRetriever.OPTION_CLOSEST,w,h))
                        try {
                            require(bitmap.width in 1..480 && bitmap.height in 1..480)
                            val bytes = ByteArrayOutputStream()
                            check(bitmap.compress(Bitmap.CompressFormat.JPEG,85,bytes))
                            val frame = bytes.toByteArray()
                            require(frame.size in 1..MAX_FRAME)
                            data.writeInt(frame.size); data.write(frame)
                        } finally { bitmap.recycle() }
                    }
                    data.flush(); file.finishWrite(output)
                } catch (e: Exception) { file.failWrite(output); throw e }
            } finally { r.release() }
        } finally { temp.delete() }
    }
    fun load(context: Context,kind: LiveSceneKind,targetW: Int,targetH: Int)=loadFrom(asset(context,kind),targetW,targetH)
    fun loadStudio(context: Context,sceneId:String,targetW:Int,targetH:Int)=loadFrom(studioAsset(context,sceneId),targetW,targetH)
    private fun loadFrom(file:AtomicFile,targetW: Int,targetH: Int): LiveStingerClip {
        val frames = ArrayList<Bitmap>()
        try {
            val scale = minOf(1f,480f/maxOf(targetW,targetH))
            val w = (targetW*scale).toInt().coerceAtLeast(2)
            val h = (targetH*scale).toInt().coerceAtLeast(2)
            DataInputStream(file.openRead()).use { data ->
                require(data.readInt() == MAGIC)
                val duration = data.readInt()
                val n = data.readInt()
                require(n == LiveStingerTiming.frameCount(duration))
                repeat(n) {
                    if(Thread.currentThread().isInterrupted)throw InterruptedException()
                    val length = data.readInt(); require(length in 1..MAX_FRAME)
                    val bytes = ByteArray(length); data.readFully(bytes)
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes,0,length,opts)
                    require(opts.outWidth in 1..480 && opts.outHeight in 1..480)
                    val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes,0,length))
                    try {
                        val out = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
                        frames.add(out)
                        val canvas = Canvas(out); canvas.drawColor(Color.BLACK)
                        val factor = maxOf(w.toFloat()/bitmap.width,h.toFloat()/bitmap.height)
                        val dw = bitmap.width*factor; val dh = bitmap.height*factor
                        val x = (w-dw)/2; val y = (h-dh)/2
                        canvas.drawBitmap(bitmap,null,RectF(x,y,x+dw,y+dh),Paint(Paint.FILTER_BITMAP_FLAG))
                    } finally { bitmap.recycle() }
                }
                return LiveStingerClip(duration,frames)
            }
        } catch (e: Exception) {
            frames.forEach { it.recycle() }; throw e
        }
    }
}
