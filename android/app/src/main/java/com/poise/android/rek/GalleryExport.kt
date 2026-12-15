package com.poise.android.rek

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Copies a finished MP4 into the phone gallery (Movies/REK). No storage permission on Android 10+. */
object GalleryExport {
    fun saveVideo(context: Context, file: File): Uri =
        saveVideoNamed(context, file,
            "REK_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(file.lastModified())) + ".mp4")

    /** Like [saveVideo] with an explicit display name (Beta 21 cleaned copies: REK_..._limpo.mp4). */
    fun saveVideoNamed(context: Context, file: File, name: String): Uri {
        require(file.exists() && file.length() > 0) { "Video file missing" }
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/REK")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)) { "Gallery insert failed" }
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { out -> file.inputStream().use { it.copyTo(out, 1 shl 20) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }; throw e
        }
        return uri
    }

    /** Opens a pending Movies/REK entry to write an MP4 straight into the gallery (Beta 20). */
    fun begin(context: Context, timeMs: Long): Pair<Uri, android.os.ParcelFileDescriptor> {
        val resolver = context.contentResolver
        val name = "REK_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(timeMs)) + ".mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/REK")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)) { "Gallery insert failed" }
        val fd = try { checkNotNull(resolver.openFileDescriptor(uri, "rw")) } catch (e: Exception) { runCatching { resolver.delete(uri, null, null) }; throw e }
        return uri to fd
    }
    fun publish(context: Context, uri: Uri) {
        context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
    }
    fun abort(context: Context, uri: Uri) { runCatching { context.contentResolver.delete(uri, null, null) } }
}
