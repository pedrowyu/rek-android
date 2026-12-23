package com.poise.android.rek

import java.net.URI
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** No credentials are persisted, included in toString, or returned in diagnostics. */
internal class LiveDestination private constructor(val host: String, val secure: Boolean, private val endpoint: String,
    private val key: String) {
    fun publishUrl() = endpoint + "/" + key

    companion object {
        private val path = Regex("/[A-Za-z0-9._~/-]{1,200}")
        private val streamKey = Regex("[A-Za-z0-9._~+-]{1,512}")
        private val dns = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9.-]{0,251}[a-zA-Z0-9])?")
        fun parse(endpoint: String, key: String): LiveDestination? = runCatching {
            val clean = endpoint.trim().trimEnd('/')
            val uri = URI(clean)
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            val host = uri.host ?: return null
            if (scheme !in listOf("rtmp", "rtmps") || uri.userInfo != null || uri.rawQuery != null ||
                uri.rawFragment != null || !dns.matches(host) || uri.port !in -1..65535 || uri.port == 0 ||
                !path.matches(uri.rawPath ?: "") || uri.rawPath.split('/').any { it == "." || it == ".." } ||
                !streamKey.matches(key.trim())) return null
            LiveDestination(host, scheme == "rtmps", clean, key.trim())
        }.getOrNull()
    }
}

/** RootEncoder 2.4.5 validates certificate chains but its socket does not enable
 * hostname verification. Add fail-closed DNS SAN checking for RTMPS. */
internal class LiveTlsTrust(private val host: String) : X509TrustManager {
    private val system = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
        init(null as KeyStore?)
    }.trustManagers.filterIsInstance<X509TrustManager>().first()

    override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = system.checkClientTrusted(chain, authType)
    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        system.checkServerTrusted(chain, authType)
        val leaf = chain.firstOrNull() ?: throw CertificateException("Missing server certificate")
        val ip = host.matches(Regex("[0-9]+(?:\\.[0-9]+){3}"))
        val matches = leaf.subjectAlternativeNames.orEmpty().any { san ->
            val type = san.getOrNull(0) as? Int
            val value = san.getOrNull(1) as? String ?: return@any false
            if (ip) type == 7 && value == host
            else type == 2 && dnsMatches(host, value)
        }
        if (!matches) throw CertificateException("Server name mismatch")
    }

    companion object {
        internal fun dnsMatches(host: String, pattern: String): Boolean {
            val h = host.lowercase(Locale.ROOT).trimEnd('.')
            val p = pattern.lowercase(Locale.ROOT).trimEnd('.')
            if (!p.contains('*')) return h == p
            // A wildcard can cover exactly one nonempty DNS label.
            if (!p.startsWith("*.") || p.count { it == '*' } != 1 || p.count { it == '.' } < 2) return false
            val suffix = p.substring(1)
            return h.endsWith(suffix) && h.removeSuffix(suffix).let { it.isNotEmpty() && !it.contains('.') }
        }
    }
}
