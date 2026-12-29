package com.japt.pocket.v2.data.campuscode

import com.japt.pocket.v2.core.crypto.WanxiaoCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CampusCodeProtocolTest {

    @Test
    fun `extracts redirect form data from hub light html or falls back safely`() {
        val html = """
            <script>
            $.ajax({
              type:"post",
              url:"/bsacs/redirect.action",
              data:'data={"ecardFunc":"HB_2DCode","flag":"wanxiao_ecardh5","systemType":"Android"}',
              success:function(msg){}
            });
            </script>
        """.trimIndent()
        assertEquals(
            """data={"ecardFunc":"HB_2DCode","flag":"wanxiao_ecardh5","systemType":"Android"}""",
            CampusCodeProtocol.extractLightRedirectData(html),
        )
        assertEquals(
            """data={"ecardFunc":"HB_2DCode","flag":"wanxiao_ecardh5"}""",
            CampusCodeProtocol.extractLightRedirectData("<html></html>"),
        )
    }

    @Test
    fun `parses hub redirect success and expired session responses`() {
        val ok = CampusCodeProtocol.parseRedirectResult(
            """{"error":false,"url":"https://ecardh5.17wanxiao.com/ecardh5/ecard_t/virtualCard.html?v=1"}""",
        )
        assertTrue(ok.ok)
        assertFalse(ok.sessionExpired)
        assertTrue(ok.url.startsWith("https://ecardh5.17wanxiao.com/"))

        val expired = CampusCodeProtocol.parseRedirectResult(
            """{"error":true,"message":"用户会话失效，请重试","errorPage":"<p>用户会话失效，请重试</p>"}""",
        )
        assertFalse(expired.ok)
        assertTrue(expired.sessionExpired)
        assertEquals("用户会话失效，请重试", expired.message)
    }

    @Test
    fun `parses bootcallback userInfo, security validation, active status and paycode`() {
        val userEnv = CampusCodeProtocol.parseBootEnvelope(
            """
            {
              "code_": 0,
              "result_": true,
              "data": {
                "name": "测试同学",
                "outid": "20260001",
                "school_id": "3109",
                "customer_id": "3109",
                "vcardStuNoHide": false,
                "rsaPublicKey": "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8A",
                "superCode": false,
                "vcDoc": {
                  "qrPageTitle": "吉职码",
                  "pwdPageTitle": "虚拟卡激活",
                  "pwdPageRows": ["请输入校园卡密码"]
                }
              }
            }
            """.trimIndent(),
        )
        assertTrue(userEnv.ok)
        val userInfo = CampusCodeProtocol.parseUserInfo(userEnv, fullOutId = "20260001")
        assertEquals("测试同学  20260001", userInfo.displayIdentity)
        assertEquals("310920260001", userInfo.wsSubscriber)
        assertEquals("吉职码", userInfo.pageTitle)
        assertEquals(listOf("请输入校园卡密码"), userInfo.pwdTips)

        val secEnv = CampusCodeProtocol.parseBootEnvelope("""{"code_":0,"data":{"code":1,"mobile":"13800138000"}}""")
        assertEquals(true to "13800138000", CampusCodeProtocol.parseSecurityValidate(secEnv))

        val statusEnv = CampusCodeProtocol.parseBootEnvelope(
            """{"code_":0,"data":{"virtualCardStatus":"1","agreementStatus":"1"}}""",
        )
        assertEquals(true to true, CampusCodeProtocol.parseActiveStatus(statusEnv))

        val codeEnv = CampusCodeProtocol.parseBootEnvelope(
            """{"code_":0,"data":{"paycode":"90123456789012345678","age":"60"}}""",
        )
        val payload = CampusCodeProtocol.parsePayCode(codeEnv, nowMillis = 1_000L, userInfo = userInfo, deviceId = "dev-1")
        assertNotNull(payload)
        assertEquals("90123456789012345678", payload!!.payCode)
        assertEquals(60, payload.refreshSeconds)
        assertEquals(61_000L, payload.expiresAtMillis)
    }

    @Test
    fun `clamps abnormal refresh interval and rejects empty paycode`() {
        val user = CampusCodeUserInfo(name = "测试", outId = "1001")
        val tooShort = CampusCodeProtocol.parseBootEnvelope("""{"code_":0,"data":{"paycode":"abc","age":3}}""")
        assertEquals(
            CampusCodeProtocol.MIN_REFRESH_SECONDS,
            CampusCodeProtocol.parsePayCode(tooShort, 0L, user, "d")?.refreshSeconds,
        )
        val tooLong = CampusCodeProtocol.parseBootEnvelope("""{"code_":0,"data":{"paycode":"abc","age":9999}}""")
        assertEquals(
            CampusCodeProtocol.MAX_REFRESH_SECONDS,
            CampusCodeProtocol.parsePayCode(tooLong, 0L, user, "d")?.refreshSeconds,
        )
        val empty = CampusCodeProtocol.parseBootEnvelope("""{"code_":0,"data":{"paycode":""}}""")
        assertNull(CampusCodeProtocol.parsePayCode(empty, 0L, user, "d"))
    }

    @Test
    fun `parses bootcallback missing app parameter as expired session and permission denied as non-expired`() {
        val env = CampusCodeProtocol.parseBootEnvelope(
            """{"code_":998,"result_":false,"message_":"缺少app参数!"}""",
        )
        assertFalse(env.ok)
        assertTrue(env.sessionExpired)

        val denied = CampusCodeProtocol.parseBootEnvelope(
            """{"code_":998,"result_":false,"message_":"【用户没有该功能权限】:HB_2DCode：userInfo"}""",
        )
        assertFalse(denied.ok)
        assertFalse(denied.sessionExpired)
    }

    @Test
    fun `parses websocket login, ping and payResult events`() {
        assertEquals(
            CampusCodeProtocol.WsEvent.LoginOk,
            CampusCodeProtocol.parsePayResultWsMessage("""{"command":"login"}"""),
        )
        assertEquals(
            CampusCodeProtocol.WsEvent.Ping,
            CampusCodeProtocol.parsePayResultWsMessage("ping"),
        )
        val event = CampusCodeProtocol.parsePayResultWsMessage(
            """
            {
              "command": "payResult",
              "merchantinfo": "第一食堂一楼",
              "json": {
                "opfare": 12.5,
                "productname": "餐饮消费",
                "paytime": "2026-12-25 12:05:00",
                "orderno": "ORD123456",
                "paystatus": "1",
                "outmessage": "支付成功"
              }
            }
            """.trimIndent(),
        )
        assertTrue(event is CampusCodeProtocol.WsEvent.PayResult)
        val result = (event as CampusCodeProtocol.WsEvent.PayResult).result
        assertTrue(result.success)
        assertEquals(12.5, result.amountYuan, 0.001)
        assertEquals("第一食堂一楼", result.merchantInfo)
        assertEquals("ORD123456", result.orderNo)
    }

    @Test
    fun `rsaEncryptWithPublicKey roundtrips cleanly with RSA keypair`() {
        val rsa = WanxiaoCrypto.generateRsa1024()
        val pem = "-----BEGIN PUBLIC KEY-----\n${rsa.publicKeyBase64}\n-----END PUBLIC KEY-----"
        val cipher = WanxiaoCrypto.rsaEncryptWithPublicKey("123456", pem)
        assertEquals("123456", WanxiaoCrypto.rsaDecrypt(cipher, rsa.privateKey))
    }

    @Test
    fun `masks 11-digit mobile numbers`() {
        assertEquals("138****8000", CampusCodeProtocol.maskMobile("13800138000"))
        assertEquals("12345", CampusCodeProtocol.maskMobile("12345"))
    }

    @Test
    fun `bootEnvelope rejects contradictory non-zero code even when success or result flag is true`() {
        val env = CampusCodeProtocol.parseBootEnvelope(
            """{"code_":500,"result_":true,"success":true,"message_":"服务端异常"}""",
        )
        assertFalse("非 0 错误码不能因 result_=true 被当作成功", env.ok)
        assertEquals(500, env.code)
    }
}
