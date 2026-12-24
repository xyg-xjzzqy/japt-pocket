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

    fun accepts(
        chain: List<X509Certificate>,
        anchors: List<X509Certificate>,
        now: Long,
        graceUntil: Long,
    ): String? {
        if (chain.isEmpty() || anchors.isEmpty()) return null
        if (graceUntil <= 0L || now > graceUntil) return null

        val leaf = chain[0]
        if (!isValidAt(leaf, now)) return null
        if (anchors.any { it.encoded.contentEquals(leaf.encoded) }) return null

        var current = leaf
        var hops = 0
        while (hops++ < MAX_HOPS) {
            val issuerDn = current.issuerX500Principal
            val anchor = anchors.firstOrNull { it.subjectX500Principal == issuerDn }
            if (anchor != null) {
                if (!isValidAt(anchor, now) || !signedBy(current, anchor)) return null
                return describe(anchor)
            }
            val next = chain.drop(1).firstOrNull {
                it.subjectX500Principal == issuerDn && !it.encoded.contentEquals(current.encoded)
            } ?: return null
            if (!isValidAt(next, now) || !signedBy(current, next)) return null
            current = next
        }
        return null
    }

    fun signedBy(child: X509Certificate, issuer: X509Certificate): Boolean =
        runCatching { child.verify(issuer.publicKey) }.isSuccess

    /** 路径上每一张证书（叶、中间、锚点）都必须当前有效；过期与尚未生效均不可回退放行。 */
    private fun isValidAt(cert: X509Certificate, now: Long): Boolean =
        now >= cert.notBefore.time && now <= cert.notAfter.time

    fun commonName(cert: X509Certificate): String = runCatching {
        Regex("CN=([^,]+)").find(cert.subjectX500Principal.name)?.groupValues?.get(1)
    }.getOrNull()?.trim().orEmpty().ifBlank { cert.subjectX500Principal.name.take(48) }

    fun dayOf(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(millis))

    private fun describe(
        anchor: X509Certificate,
    ): String = buildString {
        append("按内置锚点放行（锚点＝").append(commonName(anchor)).append('）')
    }
}

internal class AnchorPinnedTrustManager(
    private val anchors: List<X509Certificate>,
    private val system: X509TrustManager,
    private val now: () -> Long = System::currentTimeMillis,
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

        val reason = ChainAnchorCheck.accepts(presented, anchors, now(), graceUntil)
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
