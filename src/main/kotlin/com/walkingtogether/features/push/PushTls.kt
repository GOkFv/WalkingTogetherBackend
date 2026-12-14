package com.walkingtogether.features.push

import java.io.InputStream
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * TLS context for the RuStore Push API.
 *
 * vkpns.rustore.ru is issued by HARICA TLS RSA Root CA 2021, which is not present
 * in the JDK 21 default trust store. We keep the JDK default CAs and additionally
 * trust the public HARICA root shipped in resources.
 */
object PushTls {

    @Volatile
    private var cached: SSLContext? = null

    fun sslContext(): SSLContext = cached ?: synchronized(this) {
        cached ?: build().also { cached = it }
    }

    private fun build(): SSLContext {
        val defaultTm = defaultTrustManager()
        val haricaTm = haricaTrustManager()
        val composite = CompositeTrustManager(defaultTm, haricaTm)
        return SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(composite), null)
        }
    }

    private fun defaultTrustManager(): X509TrustManager {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private fun haricaTrustManager(): X509TrustManager {
        val stream: InputStream = checkNotNull(
            javaClass.getResourceAsStream("/push/harica-root.pem")
        ) { "push/harica-root.pem is missing" }
        val certificate = stream.use { input ->
            java.security.cert.CertificateFactory.getInstance("X.509")
                .generateCertificate(input)
        }
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("harica-root", certificate)
        }
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(keyStore)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private class CompositeTrustManager(
        private val first: X509TrustManager,
        private val second: X509TrustManager,
    ) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
            first.checkClientTrusted(chain, authType)
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            try {
                first.checkServerTrusted(chain, authType)
            } catch (_: Exception) {
                second.checkServerTrusted(chain, authType)
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> =
            first.acceptedIssuers + second.acceptedIssuers
    }
}
