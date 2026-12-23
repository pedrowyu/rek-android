package com.poise.android.rek

import android.content.Context
import android.content.pm.PackageManager
import com.poise.android.service.isNewer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

internal data class RekRelease(val version: String, val notes: String, val url: String,
    val size: Long, val sha256: String)

internal object RekUpdateClient {
    const val RELEASE_PAGE = "https://github.com/pedrowyu/rek-android/releases/latest"
    private const val API = "https://api.github.com/repos/pedrowyu/rek-android/releases/latest"
    private const val MAX_APK = 256L * 1024 * 1024
    private val stableTag = Regex("v[0-9]+(?:\\.[0-9]+)*")
    private val digestPattern = Regex("[a-fA-F0-9]{64}")

    internal fun validAsset(tag: String, name: String, url: String): Boolean {
        if (!stableTag.matches(tag) || !name.equals("rek-" + tag.removePrefix("v") + ".apk", ignoreCase = true)) return false
        return url == "https://github.com/pedrowyu/rek-android/releases/download/$tag/$name"
    }

    internal fun trustedDownload(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return uri.scheme == "https" && uri.userInfo == null && uri.port in listOf(-1, 443) &&
            uri.host in setOf("github.com", "release-assets.githubusercontent.com",
                "objects.githubusercontent.com", "github-releases.githubusercontent.com")
    }

    private fun connection(url: String): HttpURLConnection =
        (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", "REK-Android-Update")
        }

    suspend fun latest(current: String): RekRelease? = withContext(Dispatchers.IO) {
        val c = connection(API)
        val json = try {
            c.setRequestProperty("Accept", "application/vnd.github+json")
            check(c.responseCode == 200) { "HTTP " + c.responseCode }
            JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally { c.disconnect() }
        val tag = json.optString("tag_name")
        if (json.optBoolean("draft") || json.optBoolean("prerelease") ||
            !stableTag.matches(tag) || !isNewer(tag, current)) return@withContext null
        val assets = json.optJSONArray("assets") ?: error("APK missing")
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name")
            val url = asset.optString("browser_download_url")
            if (!validAsset(tag, name, url) || asset.optString("state") != "uploaded") continue
            val size = asset.optLong("size")
            val hash = asset.optString("digest").removePrefix("sha256:")
            check(size in 1..MAX_APK && digestPattern.matches(hash)) { "APK integrity metadata missing" }
            return@withContext RekRelease(tag.removePrefix("v"), json.optString("body").take(16000), url, size, hash.lowercase())
        }
        error("Official APK missing")
    }

    suspend fun download(context: Context, release: RekRelease, progress: suspend (Float) -> Unit): File =
        withContext(Dispatchers.IO) {
            check(validAsset("v" + release.version, release.url.substringAfterLast('/'), release.url))
            val dir = File(context.cacheDir, "rek-updates").apply { mkdirs() }
            val target = File(dir, "rek-" + release.version + ".apk")
            val partial = File(dir, "rek-" + release.version + ".part")
            dir.listFiles()?.filter { it != partial && it != target }?.forEach { it.delete() }
            partial.delete()
            var url = release.url
            var c: HttpURLConnection? = null
            try {
                for (hop in 0..5) {
                    ensureActive()
                    check(trustedDownload(url)) { "Untrusted download host" }
                    val attempt = connection(url)
                    c = attempt
                    val code = attempt.responseCode
                    if (code == 200) break
                    val next = attempt.getHeaderField("Location")
                    attempt.disconnect()
                    c = null
                    check(code in 300..399 && next != null && hop < 5) { "Download HTTP $code" }
                    url = URI(url).resolve(next).toString()
                }
                val download = checkNotNull(c)
                val digest = MessageDigest.getInstance("SHA-256")
                var read = 0L
                var previous = -1
                download.inputStream.use { input ->
                    partial.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            read += n
                            check(read <= release.size && read <= MAX_APK) { "APK size mismatch" }
                            output.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            val percent = (read * 100 / release.size).toInt()
                            if (percent != previous) {
                                previous = percent
                                progress(percent / 100f)
                            }
                        }
                    }
                }
                check(read == release.size) { "Incomplete APK" }
                val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                check(hash == release.sha256) { "APK SHA-256 mismatch" }
                target.delete()
                check(partial.renameTo(target)) { "Cannot save APK" }
                try { verifyApk(context, target, release.version) }
                catch (e: Exception) { target.delete(); throw e }
                target
            } finally {
                c?.disconnect()
                partial.delete()
            }
        }

    @Suppress("DEPRECATION")
    fun verifyApk(context: Context, file: File, version: String) {
        val pm = context.packageManager
        val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val candidate = pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: error("Invalid APK")
        check(candidate.packageName == context.packageName && candidate.versionName == version &&
            candidate.longVersionCode > installed.longVersionCode) { "APK package or version mismatch" }
        fun signers(info: android.content.pm.PackageInfo): Set<String> =
            info.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet().orEmpty()
        val expected = signers(installed)
        check(expected.isNotEmpty() && signers(candidate) == expected) { "APK signer mismatch" }
    }
}
