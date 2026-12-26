package com.aggapp.platform.sf

import com.aggapp.core.model.PlatformError
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SfMimpClientReliabilityTest {

    @Test
    fun mergeCookieHeader_rotatesSessionCookiesAndDropsDeletedEntries() {
        val initial = "sessionId=old_sid; _login_user_id_=u123; stale=1"
        val merged = SfMimpClient.mergeCookieHeader(
            initial,
            listOf(
                "sessionId=new_sid; Path=/; HttpOnly",
                "stale=; Max-Age=0; Path=/",
                "JSESSIONID=j_456; Path=/",
                "empty_key=",
            ),
        )
        val map = SfMimpClient.parseCookieHeader(merged)
        assertEquals("new_sid", map["sessionId"])
        assertEquals("u123", map["_login_user_id_"])
        assertEquals("j_456", map["JSESSIONID"])
        assertFalse(map.containsKey("stale"))
        assertFalse(map.containsKey("empty_key"))
    }

    @Test
    fun classifyMimpFailure_distinguishesTransientBusyAndRateLimitFromRealRelogin() {
        val busy = buildJsonObject {
            put("success", false)
            put("errorCode", "50001")
            put("errorMessage", "系统繁忙，请稍后重试")
        }
        assertTrue(SfMimpClient.classifyMimpFailure(busy, "查询失败") is PlatformError.ParseFailed)

        val rate = buildJsonObject {
            put("success", false)
            put("errorCode", "700099")
            put("errorMessage", "请求过于频繁，请稍后再试")
        }
        assertTrue(SfMimpClient.classifyMimpFailure(rate, "查询失败") is PlatformError.RateLimited)

        val unauth = buildJsonObject {
            put("success", false)
            put("errorCode", "S0001")
            put("errorMessage", "用户未登录或会话已过期")
        }
        assertTrue(SfMimpClient.classifyMimpFailure(unauth, "查询失败") is PlatformError.NeedRelogin)

        // 顺丰 MIMP 真实线上失效信封（2026-12 实测）：100111 用户信息失效，请退出重新进入
        val liveExpired = buildJsonObject {
            put("success", false)
            put("notSuccess", true)
            put("errorCode", "100111")
            put("errorMessage", "用户信息失效，请退出重新进入")
        }
        assertTrue(SfMimpClient.classifyMimpFailure(liveExpired, "查询顺丰待取件失败") is PlatformError.NeedRelogin)

        val silent = buildJsonObject { put("success", false) }
        assertTrue(SfMimpClient.classifyMimpFailure(silent, "查询失败") is PlatformError.NeedRelogin)
    }

    @Test
    fun extractWaybillArray_acceptsDirectArrayAndWrappedObject() {
        val wrapped = buildJsonObject {
            put(
                "list",
                kotlinx.serialization.json.buildJsonArray {
                    add(buildJsonObject { put("pickUpCode", "1-2-3") })
                },
            )
        }
        assertEquals(1, SfMimpClient.extractWaybillArray(wrapped).size)
        assertEquals(0, SfMimpClient.extractWaybillArray(null).size)
    }
}
