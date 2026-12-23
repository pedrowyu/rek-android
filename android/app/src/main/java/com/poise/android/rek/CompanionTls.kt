package com.poise.android.rek

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Date
import java.util.UUID
import javax.net.ssl.KeyManager
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.SSLEngine
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

/** Android Keystore-backed ephemeral server key, deleted when the host closes.
 * Clients pin the entire certificate's SHA-256 digest from the explicit invite. */
internal class CompanionIdentity private constructor(
    private val alias: String, val tls: SSLContext,val fingerprint: ByteArray
) {
    companion object {
        fun create(): CompanionIdentity {
            val alias = "rek_companion_" + UUID.randomUUID()
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            try {
                val now = System.currentTimeMillis()
                val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA,"AndroidKeyStore")
                generator.initialize(KeyGenParameterSpec.Builder(alias,
                    KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(2048)
                    .setDigests(KeyProperties.DIGEST_SHA256,KeyProperties.DIGEST_SHA384,KeyProperties.DIGEST_SHA512)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1,KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_PKCS1)
                    .setCertificateSubject(X500Principal("CN=REK Companion"))
                    .setCertificateSerialNumber(BigInteger(128,SecureRandom()).abs().add(BigInteger.ONE))
                    .setCertificateNotBefore(Date(now-60_000L))
                    .setCertificateNotAfter(Date(now+24*60*60*1000L))
                    .build())
                generator.generateKeyPair()
                val certificate = store.getCertificate(alias) as X509Certificate
                // Keystore keys are non-exportable. Select this exact alias without copying it.
                val key = store.getKey(alias,null) as PrivateKey
                val km = object : X509ExtendedKeyManager() {
                    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
                    override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? = null
                    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
                        if (keyType == "RSA") arrayOf(alias) else null
                    override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? =
                        if (keyType == "RSA") alias else null
                    override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?): String? =
                        if (keyType == "RSA") alias else null
                    override fun getCertificateChain(requested: String?): Array<X509Certificate>? =
                        if (requested == alias) arrayOf(certificate) else null
                    override fun getPrivateKey(requested: String?): PrivateKey? = if (requested == alias) key else null
                }
                val tls = SSLContext.getInstance("TLS").apply { init(arrayOf<KeyManager>(km),null,SecureRandom()) }
                return CompanionIdentity(alias,tls,CompanionProtocol.sha256(certificate.encoded))
            } catch (e: Exception) {
                runCatching { store.deleteEntry(alias) }; throw e
            }
        }
    }
    fun close() { runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) } } }
}

internal object CompanionTls {
    fun client(expected: ByteArray): SSLContext {
        require(expected.size==32)
        val pin = expected.copyOf()
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("No client certificates")
            }
            override fun checkServerTrusted(chain: Array<out X509Certificate>?,authType: String?) {
                val cert = chain?.singleOrNull() ?: throw CertificateException("Unexpected host chain")
                cert.checkValidity()
                if (!CompanionProtocol.equal(CompanionProtocol.sha256(cert.encoded),pin))
                    throw CertificateException("Host fingerprint mismatch")
            }
        }
        return SSLContext.getInstance("TLS").apply { init(null,arrayOf<TrustManager>(trust),SecureRandom()) }
    }
    fun restrict(socket: SSLSocket) {
        socket.enabledProtocols = socket.supportedProtocols.filter { it=="TLSv1.2" || it=="TLSv1.3" }.toTypedArray()
        require(socket.enabledProtocols.isNotEmpty())
    }
}
