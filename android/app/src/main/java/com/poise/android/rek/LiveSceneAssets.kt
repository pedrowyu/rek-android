package com.poise.android.rek

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.AtomicFile
import java.io.File
import java.util.Locale

/** Import only user-selected local artwork. Never send source URIs or file paths
 * to a stream destination. One normalized, app-private static PNG per scene. */
internal object LiveSceneAssets {
    private const val MAX_BYTES = 16L * 1024 * 1024
    private const val MAX_PIXELS = 40_000_000L
    private const val MAX_SIDE = 960

    private fun file(context: Context, kind: LiveSceneKind): File =
        File(File(context.noBackupFilesDir, "live_scene_assets").also { it.mkdirs() },
            kind.name.lowercase(Locale.ROOT) + ".png")

    fun load(context: Context, kind: LiveSceneKind): Bitmap? {
        if (kind == LiveSceneKind.GAMEPLAY) return null
        return runCatching {
            AtomicFile(file(context, kind)).openRead().use { BitmapFactory.decodeStream(it) }
        }.getOrNull()
    }

    fun importImage(context: Context, kind: LiveSceneKind, uri: Uri) {
        require(kind != LiveSceneKind.GAMEPLAY && uri.scheme == "content")
        importTo(context, file(context, kind), uri)
    }

    /** Shared bounded importer; callers choose a fixed private target, never user paths. */
    internal fun importTo(context: Context, target: File, uri: Uri, maxSide: Int = MAX_SIDE, pngOnly: Boolean = false) {
        require(uri.scheme == "content" && maxSide in 1..MAX_SIDE)
        val temp = File.createTempFile("scene_", ".tmp", context.cacheDir)
        try {
            val input = checkNotNull(context.contentResolver.openInputStream(uri))
            input.use { source ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val n = source.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= MAX_BYTES) { "Artwork too large" }
                        output.write(buffer, 0, n)
                    }
                    require(total > 0)
                }
            }
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(temp)) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                require(w > 0 && h > 0 && w.toLong() * h <= MAX_PIXELS)
                require(if (pngOnly) info.mimeType == "image/png" else info.mimeType in setOf("image/png", "image/jpeg", "image/webp"))
                val factor = minOf(1f, maxSide.toFloat() / maxOf(w, h))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize((w * factor).toInt().coerceAtLeast(1), (h * factor).toInt().coerceAtLeast(1))
            }
            try {
                val atomic = AtomicFile(target)
                val output = atomic.startWrite()
                try {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                    atomic.finishWrite(output)
                } catch (e: Exception) {
                    atomic.failWrite(output)
                    throw e
                }
            } finally { bitmap.recycle() }
        } finally { temp.delete() }
    }
}
