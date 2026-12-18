package com.japt.pocket.v2.data.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZfAuthParserTest {

    @Test
    fun extractsCsrfTokenFromLoginHtml() {
        val html = """
            <form id="loginForm">
              <input type="hidden" id="csrftoken" name="csrftoken" value="abc-123-token,xyz" />
            </form>
        """.trimIndent()
        assertEquals("abc-123-token,xyz", ZfAuthParser.extractCsrfToken(html))
        assertFalse(ZfAuthParser.requiresCaptchaOnPage(html))
    }

    @Test
    fun detectsCaptchaInputOnLoginPage() {
        val visibleHtml = """<input name="yzm" id="yzm" /><img id="kaptchaImage" src="/kaptcha" />"""
        assertTrue(ZfAuthParser.requiresCaptchaOnPage(visibleHtml))

        // 隐藏或注释里的模板占位验证码节点不应误判为已开启验证码
        val hiddenHtml = """
            <!-- <input name="yzm" /> -->
            <div style="display:none"><input name="yzm" /><img id="kaptchaImg" src="/kaptcha" /></div>
            <input type="hidden" name="yzm" value="" />
        """.trimIndent()
        assertFalse(ZfAuthParser.requiresCaptchaOnPage(hiddenHtml))
    }

    @Test
    fun parsesRsaPublicKeyPayload() {
        val key = ZfAuthParser.parsePublicKey("""{"modulus":"AL123==","exponent":"AQAB"}""")
        assertNotNull(key)
        assertEquals("AL123==", key?.modulus)
        assertEquals("AQAB", key?.exponent)
        assertNull(ZfAuthParser.parsePublicKey("""{"modulus":""}"""))
    }

    @Test
    fun identifiesSuccessRedirectsAndErrorHints() {
        assertTrue(ZfAuthParser.isLoginSuccessRedirect("/jwglxt/xtgl/index_initMenu.html?jsdm=xs", null))
        assertFalse(ZfAuthParser.isLoginSuccessRedirect("/jwglxt/xtgl/login_slogin.html", null))
        assertTrue(
            ZfAuthParser.isAuthenticatedLanding(
                "https://jwxt.japt.com.cn/jwglxt/xtgl/index_initMenu.html?jsdm=xs&_t=123&echarts=1",
                "<html><title>教学管理信息服务平台</title></html>",
            ),
        )
        assertFalse(
            ZfAuthParser.isAuthenticatedLanding(
                "https://jwxt.japt.com.cn/jwglxt/xtgl/login_slogin.html",
                "<form><input name=\"yhm\" /></form>",
            ),
        )
        val errorHtml = """<p id="tips" class="bg_danger"><span>用户名或密码不正确，请重新输入！</span></p>"""
        val hint = ZfAuthParser.extractErrorHint(errorHtml)
        assertEquals("用户名或密码不正确，请重新输入！", hint)
        assertTrue(ZfAuthParser.looksLikeCredentialError(hint))
        assertFalse(ZfAuthParser.looksLikeCaptchaError(hint))
    }
}
