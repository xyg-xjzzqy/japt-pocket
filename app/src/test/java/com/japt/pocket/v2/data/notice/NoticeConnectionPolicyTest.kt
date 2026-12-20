package com.japt.pocket.v2.data.notice

import com.japt.pocket.v2.core.network.preferIpv4
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class NoticeConnectionPolicyTest {

    @Test
    fun `ipv4 addresses are preferred without dropping or reordering within each family`() {
        val ipv6First = InetAddress.getByAddress(ByteArray(15) + byteArrayOf(1))
        val ipv4First = InetAddress.getByAddress(byteArrayOf(10.toByte(), 0, 0, 1))
        val ipv6Second = InetAddress.getByAddress(ByteArray(15) + byteArrayOf(2))
        val ipv4Second = InetAddress.getByAddress(byteArrayOf(10.toByte(), 0, 0, 2))

        val ordered = preferIpv4(listOf(ipv6First, ipv4First, ipv6Second, ipv4Second))

        assertEquals(listOf(ipv4First, ipv4Second, ipv6First, ipv6Second), ordered)
        assertEquals(4, ordered.size)
        assertTrue(ordered.containsAll(listOf(ipv6First, ipv6Second)))
    }

    @Test
    fun `ipv4 preference leaves single family results unchanged`() {
        val v4a = InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 2))
        val v4b = InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 3))
        val v6a = InetAddress.getByAddress(ByteArray(15) + byteArrayOf(3))
        val v6b = InetAddress.getByAddress(ByteArray(15) + byteArrayOf(4))

        assertEquals(listOf(v4a, v4b), preferIpv4(listOf(v4a, v4b)))
        assertEquals(listOf(v6a, v6b), preferIpv4(listOf(v6a, v6b)))
        assertEquals(emptyList<InetAddress>(), preferIpv4(emptyList()))
    }

    @Test
    fun `notice client has its own non-reusing pool while inheriting shared GET policy`() {
        val dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = emptyList()
        }
        val interceptor = Interceptor { it.proceed(it.request()) }
        val shared = OkHttpClient.Builder()
            .dns(dns)
            .addInterceptor(interceptor)
            .build()

        val notice = newNoticeHttpClient(shared)

        assertNotSame(shared.connectionPool, notice.connectionPool)
        assertSame(dns, notice.dns)
        assertSame(shared.interceptors[0], notice.interceptors[0])
        assertEquals(0, notice.connectionPool.connectionCount())
        assertNotSame(shared.connectionPool, newNoticeHttpClient(shared).connectionPool)
    }

    @Test
    fun `official article images larger than the old four megabyte limit are accepted`() {
        // 实测学校官网一篇公告的首图和第三张图分别为 4,362,821 / 4,510,536 字节。
        assertTrue(NoticeRepository.MAX_NOTICE_IMAGE_BYTES >= 4_510_536L)
        assertEquals(16L * 1024 * 1024, NoticeRepository.MAX_NOTICE_IMAGE_BYTES)
    }
}
