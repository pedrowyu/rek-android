package com.poise.android.rek

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Optional MossFormer2_SE_48K model (Beta 21): downloaded by the user, never bundled in the APK
 * and never uploaded anywhere. The weights are Alibaba SLAB's ClearerVoice-Studio model
 * (Apache-2.0); the file fetched here is the INT8 ONNX export of that checkpoint published at
 * huggingface.co/ipsilondev/MossFormer2-SE-48K-ONNX, pinned to one revision and verified by
 * SHA-256 before it is accepted. See docs/BETA-21.md for provenance and credits.
 */
object MossFormerModel {
    const val DISPLAY_NAME = "MossFormer2 SE 48K"
    const val FILE_NAME = "mossformer2-se-48k-int8.onnx"
    const val SIZE_BYTES = 94_268_636L
    const val SHA256 = "2f98c2b3d16cd30f9367181a4328a813a5455121267138836f25218467957b54"
    // Pinned revision of the export; the hash above is the real gate, the URL is just transport.
    const val URL = "https://huggingface.co/ipsilondev/MossFormer2-SE-48K-ONNX/resolve/" +
        "40dd49e2d52152d08e5a09a63a5d9465e6bf6329/model.onnx"

    fun dir(context: Context): File = File(context.filesDir, "models").apply { mkdirs() }
    fun file(context: Context): File = File(dir(context), FILE_NAME)
    fun isInstalled(context: Context): Boolean = file(context).let { it.exists() && it.length() == SIZE_BYTES }

    fun delete(context: Context) {
        file(context).delete()
        File(dir(context), "$FILE_NAME.part").delete()
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Downloads to a .part file, verifies size + SHA-256, then renames into place. A partial or
     * corrupted download is deleted, never used. [progress] receives 0..1 (download) then -1 while
     * verifying. Throws on failure or when [cancel] is set.
     */
    fun download(context: Context, cancel: AtomicBoolean, progress: (Float) -> Unit) {
        val target = file(context)
        val part = File(dir(context), "$FILE_NAME.part")
        part.delete()
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 30_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "REK")
            }
            check(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
            val total = connection.contentLengthLong.takeIf { it > 0 } ?: SIZE_BYTES
            var done = 0L
            connection.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        check(!cancel.get()) { "cancelled" }
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        progress((done.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
            check(part.length() == SIZE_BYTES) { "size ${part.length()} != $SIZE_BYTES" }
            progress(-1f)
            check(sha256(part) == SHA256) { "sha256 mismatch" }
            target.delete()
            check(part.renameTo(target)) { "rename failed" }
        } catch (e: Exception) {
            part.delete()
            throw e
        } finally {
            connection?.disconnect()
        }
    }
}
