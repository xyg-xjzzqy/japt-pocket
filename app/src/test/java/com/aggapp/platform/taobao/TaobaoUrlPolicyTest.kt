package com.aggapp.platform.taobao

import com.aggapp.core.model.PlatformError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TaobaoUrlPolicyTest {

    @Test
    fun acceptsOnlyHttpsOnTrustedTaobaoAlibabaLoginHosts() {
        assertEquals(
            "https://passport.taobao.com/havanaone/login/continue.htm?contextToken=x",
            TaobaoUrlPolicy.requireTrustedLoginUrl(
                "https://passport.taobao.com/havanaone/login/continue.htm?contextToken=x",
            ),
        )
        assertEquals(
            "https://login.m.taobao.com/havanaone/loginLegacy/sms/login.do",
            TaobaoUrlPolicy.requireTrustedLoginUrl("https://login.m.taobao.com/havanaone/loginLegacy/sms/login.do"),
        )
        TaobaoUrlPolicy.requireTrustedLoginUrl("https://passport.alibaba.com/icbu_login.htm")
        TaobaoUrlPolicy.requireTrustedLoginUrl("https://login.alibaba.com/login.htm")
        TaobaoUrlPolicy.requireTrustedLoginUrl("https://passport.tmall.com/login.htm")
        // 显式默认端口仍是 HTTPS；主机大小写规范化不受展示影响。
        TaobaoUrlPolicy.requireTrustedLoginUrl("https://Passport.Taobao.com:443/login")
    }

    @Test
    fun rejectsUntrustedSchemesLookalikesUserinfoAndMalformedPorts() {
        val rejected = listOf(
            "",
            "not a url",
            "//passport.taobao.com/login",
            "http://passport.taobao.com/login",
            "javascript:alert(1)",
            "file:///etc/hosts",
            "https://evil.example/login",
            "https://taobao.com.evil.example/login",
            "https://evil-taobao.com/login",
            "https://passport.taobao.com.evil.example/login",
            "https://passport.taobao.com./login",
            "https://passport.taobao.com@evil.example/login",
            "https://user:pass@passport.taobao.com/login",
            "https://passport.taobao.com:444/login",
            "https://passport.taobao.com:0/login",
            "https://passport.taobao.com:abc/login",
            "https://passport.taobao.com:/login",
            "https://passport.taobao.com\\@evil.example/login",
            "https://passport.taobao.com/login\r\nX-Forwarded-Host: evil.example",
            "https://login.alibaba.com.evil.example/login",
        )
        rejected.forEach { raw ->
            val error = assertThrows(PlatformError.ParseFailed::class.java) {
                TaobaoUrlPolicy.requireTrustedLoginUrl(raw)
            }
            assertEquals(TaobaoUrlPolicy.UNTRUSTED_LOGIN_REDIRECT_MESSAGE, error.detail)
        }
    }

    @Test
    fun resolvesRelativeRedirectsButRejectsCrossHostDowngradeAndProtocolRelativeTargets() {
        val current = "https://passport.taobao.com/havanaone/login/continue.htm?contextToken=x"
        assertEquals(
            "https://passport.taobao.com/iv/login_check.htm?token=1",
            TaobaoUrlPolicy.resolveTrustedLoginUrl(current, "/iv/login_check.htm?token=1"),
        )
        assertEquals(
            "https://login.m.taobao.com/havanaone/login/login.htm",
            TaobaoUrlPolicy.resolveTrustedLoginUrl(current, "https://login.m.taobao.com/havanaone/login/login.htm"),
        )
        assertEquals(
            "https://passport.taobao.com/iv/login_check.htm?token=1",
            TaobaoUrlPolicy.resolveTrustedLoginUrl(current, "//passport.taobao.com/iv/login_check.htm?token=1"),
        )
        TaobaoUrlPolicy.requireTrustedLoginUrl(
            "https://passport.taobao.com/iv/verify_modes.htm?ext={\"scene\":\"login\"}|1",
        )
        listOf(
            "",
            "   ",
            "//evil.example/steal",
            "https://evil.example/steal",
            "http://passport.taobao.com/steal",
            "https://passport.taobao.com.evil.example/steal",
            "https://passport.taobao.com@evil.example/steal",
            "https://passport.taobao.com:8443/steal",
            "https://passport.taobao.com\\@evil.example/steal",
            "/path\r\nLocation: https://evil.example",
        ).forEach { location ->
            val error = assertThrows(PlatformError.ParseFailed::class.java) {
                TaobaoUrlPolicy.resolveTrustedLoginUrl(current, location)
            }
            assertEquals(TaobaoUrlPolicy.UNTRUSTED_LOGIN_REDIRECT_MESSAGE, error.detail)
        }
    }

    @Test
    fun appendAccountQueryPreservesReturnParamsEncodesIdAndRejectsBlankOrInjection() {
        val base = "https://passport.taobao.com/havanaone/login/continue.htm?contextToken=ctx-secret"
        val url = TaobaoUrlPolicy.appendAccountQuery(base, "U1+&x=1")
        assertEquals(
            "https://passport.taobao.com/havanaone/login/continue.htm?contextToken=ctx-secret&uniqId=U1%2B%26x%3D1",
            url,
        )
        assertEquals(
            "https://passport.taobao.com/havanaone/login/continue.htm?contextToken=ctx-secret&uniqId=U1",
            TaobaoUrlPolicy.appendAccountQuery("$base&uniqId=stale-or-injected", "U1"),
        )
        listOf("", " ", "\r\n").forEach { bad ->
            val error = assertThrows(PlatformError.ParseFailed::class.java) {
                TaobaoUrlPolicy.appendAccountQuery(base, bad)
            }
            assertEquals(TaobaoUrlPolicy.APPEND_ACCOUNT_ERROR_MESSAGE, error.detail)
        }
        assertThrows(PlatformError.ParseFailed::class.java) {
            TaobaoUrlPolicy.appendAccountQuery("https://evil.example/return?x=1", "U1")
        }
    }
}
