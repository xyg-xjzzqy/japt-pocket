package com.japt.pocket.v2.core.network

import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

object ChainAnchorCheck {

    const val MAX_HOPS: Int = 8
    const val DAY_MS: Long = 24L * 60 * 60 * 1000

    fun accepts(
        chain: List<X509Certificate>,
        anchors: List<X509Certificate>,
        now: Long,
        graceUntil: Long,
    ): String? {
        if (chain.isEmpty() || anchors.isEmpty()) return null
        if (graceUntil <= 0L || now > graceUntil) return null

        val leaf = chain[0]
        if (leaf.notBefore.time > now + DAY_MS) return null
        if (anchors.any { it.encoded.contentEquals(leaf.encoded) }) return null

        var current = leaf
        var hops = 0
        while (hops++ < MAX_HOPS) {
            val issuerDn = current.issuerX500Principal
            val anchor = anchors.firstOrNull { it.subjectX500Principal == issuerDn }
            if (anchor != null) {
                if (!signedBy(current, anchor)) return null
                return describe(anchor, chain, now)
            }
            val next = chain.drop(1).firstOrNull {
                it.subjectX500Principal == issuerDn && !it.encoded.contentEquals(current.encoded)
            } ?: return null
            if (!signedBy(current, next)) return null
            current = next
        }
        return null
    }

    fun signedBy(child: X509Certificate, issuer: X509Certificate): Boolean =
        runCatching { child.verify(issuer.publicKey) }.isSuccess

    fun commonName(cert: X509Certificate): String = runCatching {
        Regex("CN=([^,]+)").find(cert.subjectX500Principal.name)?.groupValues?.get(1)
    }.getOrNull()?.trim().orEmpty().ifBlank { cert.subjectX500Principal.name.take(48) }

    fun dayOf(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(millis))

    private fun describe(
        anchor: X509Certificate,
        chain: List<X509Certificate>,
        now: Long,
    ): String = buildString {
        append("按内置锚点放行（锚点＝").append(commonName(anchor)).append('）')
        val expired = chain.filter { now > it.notAfter.time }
        if (expired.isNotEmpty()) {
            append("；证书已过期：")
            append(expired.joinToString("、") { "${commonName(it)} 止于 ${dayOf(it.notAfter.time)}" })
        }
    }
}

internal class AnchorPinnedTrustManager(
    private val anchors: List<X509Certificate>,
    private val system: X509TrustManager,
) : X509TrustManager {

    val graceUntil: Long = anchors.minOfOrNull { it.notAfter.time } ?: 0L

    @Volatile
    var lastRelaxedReason: String? = null
        private set

    @Throws(CertificateException::class)
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val presented = chain?.toList().orEmpty()
        if (presented.isEmpty()) throw CertificateException("服务端没有提供证书")

        val strictFailure = try {
            system.checkServerTrusted(chain, authType)
            lastRelaxedReason = null
            return
        } catch (e: CertificateException) {
            e
        }

        val reason = ChainAnchorCheck.accepts(presented, anchors, System.currentTimeMillis(), graceUntil)
            ?: throw strictFailure
        lastRelaxedReason = reason
    }

    @Throws(CertificateException::class)
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        system.checkClientTrusted(chain, authType)
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf(*system.acceptedIssuers)
}

internal object SchoolPinnedTls {

    val libraryTrustManager: AnchorPinnedTrustManager by lazy {
        AnchorPinnedTrustManager(
            anchors = LibraryCaPins.all.map(::parsePem),
            system = systemTrustManager(),
        )
    }

    val librarySocketFactory: SSLSocketFactory by lazy {
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(libraryTrustManager), SecureRandom())
        }.socketFactory
    }

    val libraryRelaxedReason: String? get() = libraryTrustManager.lastRelaxedReason

    private fun parsePem(pem: String): X509Certificate =
        CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(pem.toByteArray(Charsets.US_ASCII))) as X509Certificate

    private fun systemTrustManager(): X509TrustManager {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
            ?: throw IllegalStateException("系统没有可用的 X509TrustManager")
    }
}
