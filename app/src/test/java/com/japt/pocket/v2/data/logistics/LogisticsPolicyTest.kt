package com.japt.pocket.v2.data.logistics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogisticsPolicyTest {

    @Test
    fun onlyWhitelistedQueriesMayRetry() {
        listOf(
            "/api/member/get",
            "/api/attr/get",
            "/api/order/get",
            "/api/guestbook/get",
            "/api/lost/get",
            "/api/oldtrading/get",
            "/api/oldtrading/leavemsg/get",
            "/api/order/get?page=2",
            " /api/order/get ",
        ).forEach { assertTrue(it, LogisticsRequestPolicy.isRetryableRead(it)) }

        listOf(
            "/api/order/create",
            "/api/order/put",
            "/api/leavemsg/create",
            "/api/unitify/uploadfile",
            "/api/guestbook/create",
            "/api/lost/create",
            "/api/oldtrading/put",
            "/api/oldtrading/leavemsg/create",
            "/api/oldtrading/create",
            "/api/order/getX",
            "/api/order/get/create",
            "/api/order/get?next=/api/order/create",
            "/api/order/get?next=create",
            "/api/order/get?next=%2Fapi%2Forder%2Fcreate",
            "/api/order/get?page=2&next=/api/order/create",
            "/api/order/get?page=2#/api/order/create",
            "/api/order/get/../create",
            "/api/order/get/./",
            "/api/order/get%2F..%2Fcreate",
            "/api//order/get?page=2",
            "/api/order/get?page=2&",
            "/api/order/get?",
            "",
        ).forEach { assertFalse(it, LogisticsRequestPolicy.isRetryableRead(it)) }
    }

    @Test
    fun pendingWriteMessageNeverClaimsFailureOrPromptsImmediateRetry() {
        val plain = LogisticsRequestPolicy.pendingWriteMessage("")
        assertEquals(LogisticsRequestPolicy.PENDING_WRITE_MESSAGE, plain)
        assertTrue(plain.contains("可能已经提交成功"))
        assertTrue(plain.contains("核对"))
        assertTrue(plain.contains("勿立即重复"))

        val named = LogisticsRequestPolicy.pendingWriteMessage(" 发布二手物品 ")
        assertTrue(named.startsWith("「发布二手物品」"))
        assertTrue(named.contains("可能已经提交成功"))
    }

    @Test
    fun writeActionLabelsCoverAllWritesAndDefaultSafely() {
        assertEquals("提交报修", LogisticsRequestPolicy.writeActionLabel("/api/order/create?x=1"))
        assertEquals("处理报修单", LogisticsRequestPolicy.writeActionLabel("/api/order/put"))
        assertEquals("补充报修留言", LogisticsRequestPolicy.writeActionLabel("/api/leavemsg/create"))
        assertEquals("上传图片", LogisticsRequestPolicy.writeActionLabel("/api/unitify/uploadfile"))
        assertEquals("提交留言/回复", LogisticsRequestPolicy.writeActionLabel("/api/guestbook/create"))
        assertEquals("发布失物招领", LogisticsRequestPolicy.writeActionLabel("/api/lost/create"))
        assertEquals("更新二手交易", LogisticsRequestPolicy.writeActionLabel("/api/oldtrading/put"))
        assertEquals("提交二手评论", LogisticsRequestPolicy.writeActionLabel("/api/oldtrading/leavemsg/create"))
        assertEquals("发布二手物品", LogisticsRequestPolicy.writeActionLabel("/api/oldtrading/create"))
        assertEquals("操作", LogisticsRequestPolicy.writeActionLabel("/api/unknown/write"))
    }
}
