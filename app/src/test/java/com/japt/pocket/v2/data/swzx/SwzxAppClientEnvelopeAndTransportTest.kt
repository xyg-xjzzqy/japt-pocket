package com.japt.pocket.v2.data.swzx

import com.japt.pocket.v2.data.swzx.SwzxAppClient.SwzxRedirectAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SwzxAppClientEnvelopeAndTransportTest {

    // ── 响应包络判定 ─────────────────────────────────────────────────────────

    @Test
    fun topLevelSuccessFalseWithHttp200AndDataIsFailure() {
        val env = SwzxAppClient.parseEnvelope(
            """{"success":false,"code":200,"msg":"保存失败：字段校验未通过","data":{"id":"1","saved":true}}""",
            httpCode = 200,
        )
        assertFalse(env.success)
        assertNull("失败响应不能把 data 透传给调用方", env.data)
        assertEquals("保存失败：字段校验未通过", env.message)
        assertEquals(200, env.httpCode)
        assertFalse("业务失败不应被当成登录失效", env.needsRelogin)
    }

    @Test
    fun unknownOrFailedBusinessCodeWithDataIsNotSuccess() {
        val unknownCode = SwzxAppClient.parseEnvelope(
            """{"success":true,"code":99999,"msg":"未知业务状态","data":{"ok":true}}""",
            200,
        )
        assertFalse(unknownCode.success)
        assertNull(unknownCode.data)

        val failedCode = SwzxAppClient.parseEnvelope(
            """{"success":true,"code":500,"data":[{"id":1}]}""",
            200,
        )
        assertFalse(failedCode.success)
        assertNull(failedCode.data)

        val unknownWithoutFlag = SwzxAppClient.parseEnvelope(
            """{"code":40001,"data":{"id":1}}""",
            200,
        )
        assertFalse("未知业务码且无成功证据不能判成功", unknownWithoutFlag.success)
        assertNull(unknownWithoutFlag.data)
    }

    @Test
    fun nonNumericCodeOrMissingSuccessEvidenceIsFailure() {
        val malformed = SwzxAppClient.parseEnvelope(
            """{"success":true,"code":"OK","data":{"id":1}}""",
            200,
        )
        assertFalse(malformed.success)
        assertNull(malformed.data)

        val noEvidence = SwzxAppClient.parseEnvelope("""{"data":{"id":1}}""", 200)
        assertFalse("既无成功 code 又无 success=true 时不是成功", noEvidence.success)
        assertNull(noEvidence.data)

        val emptySuccess = SwzxAppClient.parseEnvelope(
            """{"success":"","code":200,"data":{"id":1}}""",
            200,
        )
        assertTrue("code=200 仍是明确的成功证据", emptySuccess.success)
    }

    @Test
    fun metaSuccessAndCodeMustAgreeWithTopLevel() {
        val topFalseMetaTrue = SwzxAppClient.parseEnvelope(
            """{"success":false,"code":200,"meta":{"success":true,"statusCode":200},"data":{"id":1}}""",
            200,
        )
        assertFalse(topFalseMetaTrue.success)
        assertNull(topFalseMetaTrue.data)

        val metaFalse = SwzxAppClient.parseEnvelope(
            """{"code":0,"data":{"id":1},"meta":{"success":false,"statusCode":200,"message":"写入失败"}}""",
            200,
        )
        assertFalse(metaFalse.success)
        assertNull(metaFalse.data)
        assertEquals("写入失败", metaFalse.message)

        val metaBadCode = SwzxAppClient.parseEnvelope(
            """{"success":true,"code":0,"meta":{"success":true,"statusCode":500},"data":{"id":1}}""",
            200,
        )
        assertFalse(metaBadCode.success)
        assertNull(metaBadCode.data)

        val bothOk = SwzxAppClient.parseEnvelope(
            """{"success":true,"code":0,"meta":{"success":true,"statusCode":200},"data":{"records":[1,2]}}""",
            200,
        )
        assertTrue(bothOk.success)
        assertNotNull(bothOk.data)
    }

    @Test
    fun httpAndPayloadMustBothIndicateSuccess() {
        val http500WithSuccessBody = SwzxAppClient.parseEnvelope(
            """{"success":true,"code":0,"data":{"id":1}}""",
            httpCode = 500,
        )
        assertFalse("HTTP 5xx 即使包络自称成功也必须失败", http500WithSuccessBody.success)
        assertNull(http500WithSuccessBody.data)

        val http200ButBusiness500 = SwzxAppClient.parseEnvelope(
            """{"success":true,"code":500,"data":{"id":1}}""",
            httpCode = 200,
        )
        assertFalse(http200ButBusiness500.success)

        val html = SwzxAppClient.parseEnvelope("<html><body>login</body></html>", 200)
        assertFalse(html.success)
        assertNull(html.data)

        val blank = SwzxAppClient.parseEnvelope("   ", 200)
        assertFalse(blank.success)
        assertNull(blank.data)
    }

    @Test
    fun legacyResponseShapesStillParseAsSuccess() {
        assertTrue(
            SwzxAppClient.parseEnvelope("""{"success":true,"code":0,"data":[]}""", 200).success,
        )
        assertTrue(
            SwzxAppClient.parseEnvelope("""{"code":200,"data":{"records":[]}}""", 200).success,
        )
        assertTrue(
            SwzxAppClient.parseEnvelope("""{"code":0,"message":"ok"}""", 200).success,
        )
        assertTrue(
            SwzxAppClient.parseEnvelope("""{"meta":{"success":true,"statusCode":200},"data":{"list":[]}}""", 200).success,
        )
        assertTrue(
            SwzxAppClient.parseEnvelope("""{"success":true}""", 200).success,
        )
        assertTrue(
            SwzxAppClient.parseEnvelope("""{"success":"true","data":{"id":1}}""", 200).success,
        )
        // 只有 data、没有任何成功标记的响应不是成功，即使 HTTP 为 200。
        assertFalse(
            SwzxAppClient.parseEnvelope("""{"data":{"records":[]}}""", 200).success,
        )
    }

    @Test
    fun sessionInvalidIsDistinguishedFromBusinessFailure() {
        val relogin = SwzxAppClient.parseEnvelope(
            """{"success":false,"code":302,"msg":"请先登录"}""",
            200,
        )
        assertFalse(relogin.success)
        assertTrue(relogin.needsRelogin)

        val reloginMetaCode = SwzxAppClient.parseEnvelope(
            """{"data":null,"meta":{"success":false,"statusCode":401,"message":"未登录"}}""",
            200,
        )
        assertFalse(reloginMetaCode.success)
        assertTrue(reloginMetaCode.needsRelogin)

        val reloginMessage = SwzxAppClient.parseEnvelope(
            """{"success":false,"code":500,"msg":"登录已过期，请重新登录"}""",
            200,
        )
        assertFalse(reloginMessage.success)
        assertTrue(reloginMessage.needsRelogin)

        val businessFailure = SwzxAppClient.parseEnvelope(
            """{"success":false,"code":500,"msg":"重复提交，已拒绝"}""",
            200,
        )
        assertFalse(businessFailure.success)
        assertFalse("业务失败不能被误判为需要重新登录", businessFailure.needsRelogin)
    }

    @Test
    fun successWithNullDataExposesNullInsteadOfJsonNull() {
        val env = SwzxAppClient.parseEnvelope("""{"success":true,"code":0,"data":null}""", 200)
        assertTrue(env.success)
        assertNull("data:null 不能以 JsonNull 冒充可解析数据", env.data)
    }

    @Test
    fun locallyAbortedPostRedirectIsNotTreatedAsSessionExpiry() {
        // 302 跳转被本地安全策略中止时，业务码必须是本地占位值；否则 postJson 会误以为会话失效而重放写请求。
        val aborted = SwzxAppClient.SwzxEnvelope(
            success = false,
            code = -1,
            message = "请求被重定向，已中止自动重发；请先核对办理结果，避免重复提交",
            data = null,
            httpCode = 302,
        )
        assertFalse(aborted.needsRelogin)
        val expired = SwzxAppClient.SwzxEnvelope(
            success = false,
            code = 302,
            message = "会话已失效，需重新登录",
            data = null,
            httpCode = 302,
        )
        assertTrue(expired.needsRelogin)
    }

    // ── 同源凭据隔离 ────────────────────────────────────────────────────────

    private fun headersFor(targetUrl: String, navigation: Boolean = false) =
        SwzxAppClient.buildHeadersForTarget(
            targetUrl = targetUrl,
            originUrl = "https://swzx.japt.com.cn",
            contextPath = "ydxg",
            navigation = navigation,
            userAgent = "JaptPocketTest/1.0",
            tokenId = "Bearer secret-token",
            userId = "20230001",
            orgId = "org-01",
            csrfTimestamp = 1734567890000L,
            csrfToken = "csrf-secret",
        )

    @Test
    fun sameOriginRequestCarriesSensitiveHeaders() {
        val headers = headersFor("https://swzx.japt.com.cn/ydxg/api/sm-dynamic-form/openapi/dynamic/save/all")
        assertEquals("Bearer secret-token", headers["Authorization"])
        assertEquals("20230001", headers["loginUserId"])
        assertEquals("org-01", headers["loginUserOrgId"])
        assertEquals("https://swzx.japt.com.cn/ydxg/", headers["Referer"])
        assertEquals("https://swzx.japt.com.cn", headers["Origin"])
        assertEquals("XMLHttpRequest", headers["X-Requested-With"])
        assertEquals("1734567890000", headers["csrfTimestamp"])
        assertEquals("csrf-secret", headers["csrfToken"])
    }

    @Test
    fun crossOriginRedirectTargetNeverReceivesSensitiveHeaders() {
        val targets = listOf(
            "https://evil.example.com/steal",
            "https://swzx.japt.com.cn.evil.example/steal",
            "http://swzx.japt.com.cn/ydxg/api", // 协议降级，不同源
            "https://swzx.japt.com.cn:8443/ydxg/api", // 端口不同
            "https://swzx.japt.com.cn@evil.example/steal",
            "https://evil.example/?next=https://swzx.japt.com.cn/ydxg/",
            "not a url",
        )
        val forbidden = listOf(
            "Authorization",
            "loginUserId",
            "loginUserOrgId",
            "Origin",
            "Referer",
            "Cookie",
            "X-Requested-With",
            "csrfTimestamp",
            "csrfToken",
        )
        targets.forEach { target ->
            val headers = headersFor(target)
            forbidden.forEach { name ->
                assertNull("跨域目标 $target 不应收到 $name", headers[name])
            }
            assertEquals("JaptPocketTest/1.0", headers["User-Agent"])
            assertNotNull(headers["Accept"])
        }
    }

    @Test
    fun sameOriginNavigationKeepsLoginHeadersButOmitsCsrfAndXhrHeaders() {
        val headers = headersFor("https://swzx.japt.com.cn/ydxg/shiro-cas", navigation = true)
        assertEquals("Bearer secret-token", headers["Authorization"])
        assertEquals("20230001", headers["loginUserId"])
        assertNull(headers["X-Requested-With"])
        assertNull(headers["csrfToken"])
    }

    @Test
    fun sameOriginComparisonChecksSchemeHostAndEffectivePort() {
        assertTrue(SwzxAppClient.isSameOrigin("https://swzx.japt.com.cn/a", "https://swzx.japt.com.cn"))
        assertTrue(SwzxAppClient.isSameOrigin("HTTPS://SWZX.JAPT.COM.CN/a", "https://swzx.japt.com.cn:443"))
        assertFalse(SwzxAppClient.isSameOrigin("http://swzx.japt.com.cn/a", "https://swzx.japt.com.cn"))
        assertFalse(SwzxAppClient.isSameOrigin("https://swzx.japt.com.cn/a", "https://swzx.japt.com.cn:8443"))
        assertFalse(SwzxAppClient.isSameOrigin("https://evil.swzx.japt.com.cn/a", "https://swzx.japt.com.cn"))
        assertFalse(SwzxAppClient.isSameOrigin("https://swzx.japt.com.cn.evil.com/a", "https://swzx.japt.com.cn"))
        assertFalse(SwzxAppClient.isSameOrigin("", "https://swzx.japt.com.cn"))
    }

    // ── 重定向/写请求策略 ───────────────────────────────────────────────────

    @Test
    fun nonIdempotentPostNeverAutoFollowsRedirect() {
        listOf(301, 302, 303, 307, 308).forEach { code ->
            val action = SwzxAppClient.decideRedirect(
                code = code,
                currentMethod = "POST",
                resolvedUrl = "https://swzx.japt.com.cn/ydxg/api/sm-bpm-expansion/processdefine/saveProcessInfo",
                allowPostRedirectAsGet = false,
            )
            assertEquals(
                "POST 遇到 $code 不得自动重发（包括 307/308 保持 POST 与 301/302/303 改 GET）",
                SwzxRedirectAction.ABORT_UNSAFE_POST_REDIRECT,
                action,
            )
        }
    }

    @Test
    fun onlyLoginHandshakePostMayDowngradeToSameOriginGet() {
        val resolved = "https://swzx.japt.com.cn/ydxg/home"
        listOf(301, 302, 303).forEach { code ->
            assertEquals(
                SwzxRedirectAction.FOLLOW_GET,
                SwzxAppClient.decideRedirect(code, "POST", resolved, allowPostRedirectAsGet = true),
            )
        }
        assertEquals(
            SwzxRedirectAction.ABORT_UNSAFE_POST_REDIRECT,
            SwzxAppClient.decideRedirect(307, "POST", resolved, allowPostRedirectAsGet = true),
        )
    }

    @Test
    fun getRedirectsOnlyFollowSameOriginAndAreBlockedAcrossOrigins() {
        assertEquals(
            SwzxRedirectAction.FOLLOW_SAME_METHOD,
            SwzxAppClient.decideRedirect(302, "GET", "/ydxg/api/list"),
        )
        assertEquals(
            SwzxRedirectAction.FOLLOW_SAME_METHOD,
            SwzxAppClient.decideRedirect(302, "GET", "http://swzx.japt.com.cn/ydxg/api/list"),
        )
        assertEquals(
            SwzxRedirectAction.FOLLOW_SAME_METHOD,
            SwzxAppClient.decideRedirect(302, "GET", "api/list?tab=1"),
        )
        assertEquals(
            SwzxRedirectAction.ABORT_CROSS_ORIGIN,
            SwzxAppClient.decideRedirect(302, "GET", "//evil.example/collect"),
        )
        assertEquals(
            SwzxRedirectAction.ABORT_CROSS_ORIGIN,
            SwzxAppClient.decideRedirect(302, "GET", "https://evil.example/collect?token=1"),
        )
        assertEquals(
            SwzxRedirectAction.SESSION_EXPIRED,
            SwzxAppClient.decideRedirect(302, "GET", "/ydxg/shiro-cas?ticket=ST-1"),
        )
        assertEquals(
            SwzxRedirectAction.INVALID,
            SwzxAppClient.decideRedirect(302, "GET", "   "),
        )
        assertEquals(
            "https://Swzx.Japt.Com.Cn/ydxg/api/list",
            SwzxAppClient.upgradeSwzxHttps("HtTp://Swzx.Japt.Com.Cn/ydxg/api/list"),
        )
        assertEquals(
            "http://swzx.japt.com.cn.evil.example/ydxg/api/list",
            SwzxAppClient.upgradeSwzxHttps("http://swzx.japt.com.cn.evil.example/ydxg/api/list"),
        )
    }
}
