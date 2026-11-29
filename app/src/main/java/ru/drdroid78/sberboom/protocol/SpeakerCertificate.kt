package ru.drdroid78.sberboom.protocol

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * Certificate observation only. The handshake is deliberately rejected;
 * no application data, PIN token, or credentials may be sent on this socket.
 * The caller must obtain explicit trust before using the existing pinned client.
 */
object SpeakerCertificate {
    suspend fun fetch(host: String, port: Int): String = withContext(Dispatchers.IO) {
        var observed: X509Certificate? = null
        val observer = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("Client authentication not supported")
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull() ?: throw CertificateException("Missing certificate")
                leaf.checkValidity()
                observed = leaf
                throw CertificateException("Observation only: explicit trust required")
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(observer), SecureRandom())
        Socket().use { raw ->
            raw.connect(InetSocketAddress(host, port), 8_000)
            raw.soTimeout = 8_000
            (context.socketFactory.createSocket(raw, host, port, true) as SSLSocket).use { tls ->
                tls.soTimeout = 8_000
                try {
                    tls.startHandshake()
                    error("Certificate observation must not establish a trusted TLS connection")
                } catch (e: SSLException) {
                    if (observed == null) throw e
                }
            }
        }
        val certificate = observed ?: error("Колонка не предоставила TLS-сертификат")
        fingerprint(certificate.encoded)
    }

    internal fun fingerprint(encoded: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(encoded)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
