package com.poise.android.rek

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import java.io.File

/** One recording shown in the in-app gallery: a MediaStore entry (Movies/REK) or an app file. */
data class RekVideo(val uri: Uri, val file: File?, val name: String, val dateMs: Long, val durationMs: Long, val bytes: Long)

/** Lists REK recordings: Movies/REK in the phone gallery plus finished videos kept only in the app. */
object GalleryRepo {
    fun list(context: Context): List<RekVideo> {
        val out = mutableListOf<RekVideo>()
        runCatching {
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val projection = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.DURATION, MediaStore.Video.Media.SIZE)
            context.contentResolver.query(collection, projection, "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?", arrayOf("Movies/REK%"),
                "${MediaStore.Video.Media.DATE_ADDED} DESC")?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    out.add(RekVideo(ContentUris.withAppendedId(collection, id), null, c.getString(1) ?: "REK", c.getLong(2) * 1000, c.getLong(3), c.getLong(4)))
                }
            }
        }
        runCatching {
            File(context.filesDir, "recordings").listFiles { f -> f.name.endsWith("_rek.mp4") || f.name.endsWith("_screen.mp4") }?.forEach { f ->
                out.add(RekVideo(Uri.fromFile(f), f, f.name, f.lastModified(), duration(f), f.length()))
            }
        }
        return out.sortedByDescending { it.dateMs }
    }

    private fun duration(file: File): Long = runCatching {
        MediaMetadataRetriever().run {
            try { setDataSource(file.absolutePath); extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L } finally { release() }
        }
    }.getOrDefault(0L)

    fun thumbnail(context: Context, v: RekVideo): Bitmap? = runCatching {
        val size = Size(360, 640)
        if (v.file != null) ThumbnailUtils.createVideoThumbnail(v.file, size, null) else context.contentResolver.loadThumbnail(v.uri, size, null)
    }.getOrNull()

    fun sizeLabel(bytes: Long): String = when {
        bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
        bytes >= 1L shl 20 -> "%.0f MB".format(bytes / (1L shl 20).toDouble())
        else -> "%.0f KB".format(bytes / 1024.0)
    }
}
