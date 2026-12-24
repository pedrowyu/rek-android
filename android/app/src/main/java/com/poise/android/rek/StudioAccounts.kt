package com.poise.android.rek

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.mutableStateMapOf
import java.net.URI
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

/**
 * Provider OAuth tokens never enter Android. The broker session is an opaque,
 * revocable handle: pending authorizations live 10 minutes, connected
 * sessions slide for 30 idle days up to a 90-day absolute cap, and the server
 * refreshes provider access tokens itself. The handle is persisted only
 * AES-GCM-encrypted under a non-exportable AndroidKeyStore key, in private
 * preferences of an allowBackup=false app. Disconnect revokes at the provider.
 */
internal class StudioAccountSession(
    val origin: String,
    val provider: String,
    val token: String,
    val browser: String,
    /** Epoch millis when this state stops being usable without renewal. */
    val expiresAt: Long,
    val name: String = "",
    val connected: Boolean = false,
) {
    fun ready(name: String, expiresInSeconds: Long) = StudioAccountSession(
        origin, provider, token, browser,
        System.currentTimeMillis() + expiresInSeconds.coerceAtLeast(0) * 1000L, name, true,
    )
}

internal class StudioAccountTarget(val endpoint: String, val key: String, val category: String? = null)

internal class StudioAccounts {
    companion object { val PROFILES = setOf(LiveProfile.YOUTUBE, LiveProfile.TWITCH, LiveProfile.KICK) }
    val sessions = mutableStateMapOf<LiveProfile, StudioAccountSession>()
}

/** Stable broker error code, e.g. reauth_required, quota_exceeded. */
internal class StudioAccountException(val code: String, val http: Int = 0) : Exception(code) {
    /** True when retrying later can work without a new authorization. */
    val transient get() = code in setOf("provider_unavailable", "rate_limited", "network", "not_ready")
    val terminal get() = code in setOf("session_expired", "reauth_required", "scope_missing", "error")
}

internal object StudioAccountStore {
    private const val PREFS = "rek_studio_accounts"
    private const val ALIAS = "rek_studio_account_key"

    private fun key(): javax.crypto.SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    fun save(context: Context, profile: LiveProfile, session: StudioAccountSession) {
        runCatching {
            val plain = JSONObject()
                .put("origin", session.origin).put("provider", session.provider)
                .put("token", session.token).put("browser", session.browser)
                .put("expiresAt", session.expiresAt).put("name", session.name)
                .put("connected", session.connected)
                .toString().toByteArray(Charsets.UTF_8)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val packed = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(cipher.doFinal(plain), Base64.NO_WRAP)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(profile.name, packed).apply()
        }
    }

    fun load(context: Context, profile: LiveProfile, origin: String): StudioAccountSession? = runCatching {
        val packed = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(profile.name, null) ?: return null
        val (iv, data) = packed.split(":", limit = 2).let { it[0] to it[1] }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        val json = JSONObject(String(cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)), Charsets.UTF_8))
        val session = StudioAccountSession(
            json.getString("origin"), json.getString("provider"), json.getString("token"),
            json.optString("browser"), json.getLong("expiresAt"),
            json.optString("name"), json.optBoolean("connected"),
        )
        // A build pointed at another broker must not reuse handles.
        if (session.origin != origin || session.provider != StudioAccountApi.provider(profile) ||
            session.expiresAt <= System.currentTimeMillis() ||
            !session.token.matches(Regex("[A-Za-z0-9_-]{43}"))
        ) {
            clear(context, profile); null
        } else session
    }.getOrElse { clear(context, profile); null }

    fun clear(context: Context, profile: LiveProfile) {
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(profile.name).apply()
        }
    }
}

internal object StudioAccountApi {
    fun origin(value: String): String? = runCatching {
        val u = URI(value.trim())
        require(u.scheme == "https" && !u.host.isNullOrBlank() && u.userInfo == null &&
            u.rawPath.orEmpty().isEmpty() && u.rawQuery == null && u.rawFragment == null)
        require(u.port in -1..65535 && u.port != 0)
        u.toASCIIString()
    }.getOrNull()

    fun provider(profile: LiveProfile) = profile.name.lowercase(java.util.Locale.ROOT)

    private fun request(
        base: String, path: String, method: String,
        token: String? = null, body: JSONObject? = null,
    ): JSONObject {
        val conn = try {
            URI(checkNotNull(origin(base)) + path).toURL().openConnection() as HttpsURLConnection
        } catch (e: Exception) {
            throw StudioAccountException("network")
        }
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 12000; conn.readTimeout = 20000
            conn.requestMethod = method
            conn.setRequestProperty("Accept", "application/json")
            token?.let { conn.setRequestProperty("Authorization", "Bearer " + it) }
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val bytes = stream?.use { input ->
                val output = java.io.ByteArrayOutputStream(); val buffer = ByteArray(4096)
                while (true) {
                    val n = input.read(buffer); if (n < 0) break
                    require(output.size() + n <= 65536); output.write(buffer, 0, n)
                }
                output.toByteArray()
            } ?: ByteArray(0)
            val json = runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrNull()
            if (status !in 200..299) {
                throw StudioAccountException(json?.optString("error")?.takeIf { it.isNotBlank() }
                    ?: "provider_unavailable", status)
            }
            return json ?: throw StudioAccountException("provider_unavailable", status)
        } catch (e: StudioAccountException) {
            throw e
        } catch (e: Exception) {
            throw StudioAccountException("network")
        } finally {
            conn.disconnect()
        }
    }

    fun start(base: String, profile: LiveProfile): StudioAccountSession {
        require(profile in StudioAccounts.PROFILES)
        val p = provider(profile)
        val response = request(base, "/v1/connect/" + p, "POST", body = JSONObject())
        val token = response.getString("session")
        require(token.matches(Regex("[A-Za-z0-9_-]{43}")))
        val browser = response.getString("browser")
        val u = URI(browser)
        require(u.scheme == "https" && u.rawAuthority == URI(base).rawAuthority &&
            u.rawPath.startsWith("/authorize/") && u.userInfo == null &&
            u.rawQuery == null && u.rawFragment == null)
        val ttl = response.optLong("pendingExpiresIn", 600).coerceIn(1, 3600)
        return StudioAccountSession(base, p, token, browser, System.currentTimeMillis() + ttl * 1000L)
    }

    /** Null while the browser authorization is still pending. */
    fun status(s: StudioAccountSession): StudioAccountSession? {
        if (!s.connected && System.currentTimeMillis() >= s.expiresAt) {
            throw StudioAccountException("session_expired")
        }
        val json = request(s.origin, "/v1/session", "GET", s.token)
        return when (json.getString("status")) {
            "pending" -> null
            "connected" -> s.ready(
                json.optString("account").take(80),
                json.optLong("expiresIn", 0),
            )
            else -> throw StudioAccountException("error")
        }
    }

    fun prepare(
        s: StudioAccountSession, title: String, description: String,
        privacy: String, madeForKids: Boolean, resolution: Int, category: String,
    ): StudioAccountTarget {
        require(s.connected && s.provider != "tiktok")
        val json = request(
            s.origin, "/v1/prepare", "POST", s.token,
            JSONObject().put("title", title.trim())
                .put("description", description.trim())
                .put("privacy", privacy).put("madeForKids", madeForKids)
                .put("resolution", resolution).put("category", category.trim()),
        )
        val endpoint = json.getString("endpoint"); val key = json.getString("key")
        if (LiveDestination.parse(endpoint, key)?.secure != true) {
            throw StudioAccountException("unsupported_ingest")
        }
        return StudioAccountTarget(endpoint, key, json.optString("category").takeIf { it.isNotBlank() })
    }

    /** Returns true when the provider confirmed revocation. */
    fun disconnect(s: StudioAccountSession): Boolean =
        request(s.origin, "/v1/session", "DELETE", s.token).optBoolean("revoked", false)
}
