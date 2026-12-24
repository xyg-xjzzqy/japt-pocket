package com.japt.pocket.v2.core.network

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager

/**
 * 内置锚点回退只放宽系统信任链，不放宽时间有效期：
 * 假系统 TrustManager 一律拒绝，使用已签名的测试证书链验证叶/中间/锚点及时间边界。
 */
class SchoolPinnedTlsValidityTest {

    private val rejectingSystem = object : X509TrustManager {
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException("strict system trust rejection for test")
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException("client auth not used")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private fun cert(name: String): X509Certificate {
        val loader = checkNotNull(javaClass.classLoader) { "test class loader unavailable" }
        val stream = checkNotNull(loader.getResourceAsStream("tls/$name.pem")) {
            "missing test certificate tls/$name.pem"
        }
        return stream.use {
            CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(it.readBytes())) as X509Certificate
        }
    }

    private fun assertFallbackRejects(
        chain: List<X509Certificate>,
        anchor: X509Certificate,
        now: Long,
    ) {
        assertNull(
            "validity violation must not be accepted: $chain",
            ChainAnchorCheck.accepts(chain, listOf(anchor), now, anchor.notAfter.time),
        )
        val manager = AnchorPinnedTrustManager(listOf(anchor), rejectingSystem) { now }
        assertThrows(CertificateException::class.java) {
            manager.checkServerTrusted(chain.toTypedArray(), "RSA")
        }
        assertNull(manager.lastRelaxedReason)
    }

    @Test
    fun normalWithinValidityChainIsStillAcceptedAndFallbackRecordsReason() {
        val root = cert("root")
        val intermediate = cert("intValid")
        val leaf = cert("leafValid")
        val now = leaf.notBefore.time + (leaf.notAfter.time - leaf.notBefore.time) / 2L
        val chain = listOf(leaf, intermediate)

        assertNotNull(ChainAnchorCheck.accepts(chain, listOf(root), now, root.notAfter.time))
        val manager = AnchorPinnedTrustManager(listOf(root), rejectingSystem) { now }
        manager.checkServerTrusted(chain.toTypedArray(), "RSA")
        assertNotNull(manager.lastRelaxedReason)
        assertTrue(manager.lastRelaxedReason!!.contains("root"))
    }

    @Test
    fun expiredLeafIsRejectedEvenWhenIssuerAndAnchorAreValid() {
        val leaf = cert("leafExpired")
        val now = leaf.notAfter.time + 1L
        assertFallbackRejects(listOf(leaf, cert("intValid")), cert("root"), now)
    }

    @Test
    fun notYetValidLeafInsideOldOneDayGraceIsRejected() {
        val leaf = cert("leafNearFuture")
        // 旧实现允许 notBefore 在 now 之后至多一天；取提前 6 小时专门覆盖该放宽窗口。
        val now = leaf.notBefore.time - 6L * 60L * 60L * 1000L
        assertFallbackRejects(listOf(leaf, cert("intValid")), cert("root"), now)
    }

    @Test
    fun expiredIntermediateIsRejectedEvenWhenLeafIsCurrentlyValid() {
        val intermediate = cert("intExpired")
        val leaf = cert("leafUnderExpiredInt")
        val now = maxOf(leaf.notBefore.time, intermediate.notAfter.time + 1L)
        assertTrue(now >= leaf.notBefore.time && now <= leaf.notAfter.time)
        assertTrue(now > intermediate.notAfter.time)
        assertFallbackRejects(listOf(leaf, intermediate), cert("root"), now)
    }

    @Test
    fun notYetValidIntermediateIsRejectedEvenWhenLeafIsCurrentlyValid() {
        val intermediate = cert("intFutureNear")
        val leaf = cert("leafUnderFutureInt")
        val now = intermediate.notBefore.time - 6L * 60L * 60L * 1000L
        assertTrue(now >= leaf.notBefore.time && now <= leaf.notAfter.time)
        assertTrue(now < intermediate.notBefore.time)
        assertFallbackRejects(listOf(leaf, intermediate), cert("root"), now)
    }

    @Test
    fun notYetValidBuiltInAnchorIsRejectedEvenWhenLeafAndGraceWindowLookValid() {
        val anchor = cert("rootFuture")
        val leaf = cert("leafUnderFutureRoot")
        val now = leaf.notBefore.time + 1L
        assertTrue(now < anchor.notBefore.time)
        assertTrue(now <= anchor.notAfter.time)
        assertFallbackRejects(listOf(leaf), anchor, now)
    }

    @Test
    fun validityBoundariesAreInclusiveAndOneMillisecondOutsideIsRejected() {
        val root = cert("root")
        val intermediate = cert("intValid")
        val leaf = cert("leafValid")
        val chain = listOf(leaf, intermediate)
        val anchors = listOf(root)
        val grace = root.notAfter.time

        assertNull(ChainAnchorCheck.accepts(chain, anchors, leaf.notBefore.time - 1L, grace))
        assertNotNull(ChainAnchorCheck.accepts(chain, anchors, leaf.notBefore.time, grace))
        assertNotNull(ChainAnchorCheck.accepts(chain, anchors, leaf.notAfter.time, grace))
        assertNull(ChainAnchorCheck.accepts(chain, anchors, leaf.notAfter.time + 1L, grace))
    }
}
