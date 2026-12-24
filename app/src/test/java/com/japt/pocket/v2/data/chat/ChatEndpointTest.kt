package com.japt.pocket.v2.data.chat

import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatEndpointTest {
    @Test
    fun resolve_rebuildsThePinnedChatHostOverHttps() {
        val endpoint = ChatEndpoint.resolve()
        val host = ChatEndpoint.host()
        val octets = host.split('.')

        assertEquals("https", endpoint.scheme)
        assertEquals(host, endpoint.host)
        assertEquals(443, endpoint.port)
        assertTrue(endpoint.encodedPath.isEmpty() || endpoint.encodedPath == "/")
        assertTrue(endpoint.username.isEmpty())
        assertTrue(endpoint.password.isEmpty())
        assertEquals(4, octets.size)
        assertTrue(octets.all { it.toIntOrNull() in 1..255 })
        assertTrue(host.none { it.isWhitespace() })
    }

    @Test
    fun encodedEndpoint_matchesCommittedReleaseIdentity() {
        // 只验证摘要，源文件和测试中都不保存明文主机地址。
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(ChatEndpoint.host().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02X".format(it) }

        assertEquals("402BA76077ABB429148D91357611922062553A9C25D227846E1C47A91D05139E", digest)
    }

}
