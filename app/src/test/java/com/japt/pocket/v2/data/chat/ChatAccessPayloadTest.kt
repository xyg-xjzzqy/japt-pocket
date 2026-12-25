package com.japt.pocket.v2.data.chat

import kotlinx.serialization.decodeFromString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ChatAccessPayloadTest {
    @Test
    fun pendingApplicationAcceptsNullReviewedAtFromProduction() {
        val raw = """
            {"ok":true,"application":{"id":2,"student_id":"20240042","device_id":"diag…only","status":"pending","created_at":1798101933511,"updated_at":1798101933511,"reviewed_at":null,"reviewed_by":null,"reject_reason":null,"blacklisted":false},"status":"pending","message":"申请已提交，请等待管理员审核"}
        """.trimIndent()

        val response = chatJson.decodeFromString<ChatAccessResponse>(raw)

        assertEquals("pending", response.status)
        assertEquals("20240042", response.application?.studentId)
        assertNull(response.application?.reviewedAt)
        assertFalse(response.canChat)
    }

    @Test
    fun approvedApplicationStillReadsReviewedTimestamp() {
        val raw = """
            {"ok":true,"status":"approved","canChat":true,"application":{"id":3,"student_id":"20240042","status":"approved","created_at":1000,"updated_at":2000,"reviewed_at":2000,"reviewed_by":"管理员","reject_reason":null,"blacklisted":false}}
        """.trimIndent()

        val response = chatJson.decodeFromString<ChatAccessResponse>(raw)

        assertEquals(2000L, response.application?.reviewedAt)
        assertEquals("管理员", response.application?.reviewedBy)
        assertEquals(true, response.canChat)
    }
}
