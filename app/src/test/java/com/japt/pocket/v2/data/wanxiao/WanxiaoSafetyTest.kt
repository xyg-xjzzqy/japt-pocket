package com.japt.pocket.v2.data.wanxiao

import com.japt.pocket.v2.core.error.AppError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 完美校园仓库纯 JVM 回归：
 * - 缓存键按账号隔离；旧快照/旧请求的代次不变量；
 * - 非幂等登录/短信业务失败不被吞成成功；
 * - SMS 并发最终只保留序号最大的票据，clear（登出/换号）使旧票据全部失效；
 * - 倒计时以绝对截止时间计算，跨午夜/长时间后台不提前归零。
 */
class WanxiaoSafetyTest {

    private class FakeClock(var now: Long = 1_700_000_000_000L) {
        fun advance(ms: Long) {
            now += ms
        }
    }

    private fun parseObj(raw: String): JsonObject =
        Json.parseToJsonElement(raw) as JsonObject

    // ---------- 缓存键按账号隔离 ----------

    @Test
    fun cacheTagAndKeyAreIsolatedPerAccount() {
        val a = WanxiaoCardRepository.accountTagFor("13800000001")
        val b = WanxiaoCardRepository.accountTagFor("13800000002")
        assertEquals(a, WanxiaoCardRepository.accountTagFor(" 13800000001 "))
        assertNotEquals(a, b)
        assertEquals(24, a.length)
        // 明文手机号不得出现在缓存键/tag 中
        assertFalse(a.contains("13800000001"))
        assertFalse(WanxiaoCardRepository.cacheKeyForTag(a).contains("13800000001"))
        assertNotEquals(
            WanxiaoCardRepository.cacheKeyForTag(a),
            WanxiaoCardRepository.cacheKeyForTag(b),
        )
        assertTrue(WanxiaoCardRepository.cacheKeyForTag(a).startsWith("wanxiao_campus_card_v1_"))
        // 旧版全局 key 不再用于账号数据
        assertNotEquals("wanxiao_campus_card_v1", WanxiaoCardRepository.cacheKeyForTag(a))
    }

    // ---------- 订单/业务失败不得误报成功 ----------

    @Test
    fun wanxiaoBusinessFailureIsNeverSuccess() {
        val ok = parseObj("""{"result_":"true","message_":"ok"}""")
        assertTrue(WanxiaoCardRepository.isWanxiaoResultOk(ok))
        assertNull(WanxiaoCardRepository.wanxiaoFailureMessage(ok, "默认失败"))

        val fail = parseObj("""{"result_":"false","message_":"验证码错误"}""")
        assertFalse(WanxiaoCardRepository.isWanxiaoResultOk(fail))
        assertEquals("验证码错误", WanxiaoCardRepository.wanxiaoFailureMessage(fail, "默认失败"))

        // 缺字段/空对象/超时错误体都不能被当成成功
        assertEquals("默认失败", WanxiaoCardRepository.wanxiaoFailureMessage(parseObj("{}"), "默认失败"))
        assertFalse(WanxiaoCardRepository.isWanxiaoResultOk(parseObj("""{"result_":"1"}""")))
        assertFalse(WanxiaoCardRepository.isWanxiaoResultOk(parseObj("""{"result_":1}""")))
        assertFalse(WanxiaoCardRepository.isWanxiaoResultOk(parseObj("""{"result_":"yes"}""")))
        assertFalse(WanxiaoCardRepository.isWanxiaoResultOk(parseObj("""{"result_":null}""")))
        assertFalse(WanxiaoCardRepository.isWanxiaoResultOk(parseObj("""{"result_":false,"message_":"验证码错误"}""")))
        // JSON 布尔 true 与字符串 "true" 一样是显式成功标记（不同序列化端的合法表示），
        // 但不能把数字/缺失/false/其他字符串宽松判成功。
        val boolOk = parseObj("""{"result_":true,"message_":"ok"}""")
        assertTrue(WanxiaoCardRepository.isWanxiaoResultOk(boolOk))
        assertNull(WanxiaoCardRepository.wanxiaoFailureMessage(boolOk, "默认失败"))
        assertFalse(WanxiaoCardRepository.isWanxiaoResultOk(parseObj("""{"result_":" true"}""")))
        assertEquals("超时", WanxiaoCardRepository.wanxiaoFailureMessage(parseObj("""{"message_":"超时"}"""), "默认失败"))
    }

    @Test
    fun cardBalanceParserRejectsFailureAndAcceptsValidData() {
        val valid = WanxiaoCardRepository.parseXykBaseInfo(
            """{"code_":"0","body":{"_result":1,"data":{"mainFare":"12.34","subsidyFare":"1.01","cardNo":"C1","outid":"20240001","name":"张三","status":"1"}}}""",
        )
        assertEquals(12.34, valid.mainFare, 0.0001)
        assertEquals(1.01, valid.subsidyFare, 0.0001)
        assertEquals(13.35, valid.totalBalance, 0.0001)
        assertEquals("正常", valid.cardStatus)
        assertEquals("C1", valid.cardNo)
        assertEquals("20240001", valid.studentId)

        assertParseFailure { WanxiaoCardRepository.parseXykBaseInfo("""{"code_":"0","body":{"_result":0,"_message":"token失效"}}""") }
        assertParseFailure { WanxiaoCardRepository.parseXykBaseInfo("""{"code_":"500","message_":"服务异常"}""") }
        assertParseFailure { WanxiaoCardRepository.parseXykBaseInfo("""{"code_":"0","body":{"_result":1,"data":{}}}""") }
        assertParseFailure { WanxiaoCardRepository.parseXykBaseInfo("""{"code_":"0","body":{"_result":1,"data":{"mainFare":"NaN"}}}""") }
        assertParseFailure { WanxiaoCardRepository.parseXykBaseInfo("<html>gateway timeout</html>") }
    }

    @Test
    fun tradeParserThrowsOnFailureInsteadOfReturningEmptyToTriggerOldCache() {
        assertParseFailure { WanxiaoCardRepository.parseTradeDetail("""{"code_":"0","body":{"_result":0,"_message":"查询失败"}}""") }
        assertParseFailure { WanxiaoCardRepository.parseTradeDetail("""{"code_":"500","message_":"服务异常"}""") }
        assertParseFailure { WanxiaoCardRepository.parseTradeDetail("timeout") }

        val rows = WanxiaoCardRepository.parseTradeDetail(
            """{"code_":"0","body":{"_result":1,"data":[{"journo":"J1","opfare":"-12.50","accdscrp":"食堂消费","termName":"一食堂","businessopdt":"2026-12-19 12:00:00","oddfare":"88.20","type":0}]}}""",
        )
        assertEquals(1, rows.size)
        assertEquals("J1", rows[0].id)
        assertEquals(12.5, rows[0].amountYuan, 0.0001)
        assertFalse(rows[0].isIncome)
        assertEquals(88.2, rows[0].balanceAfterYuan!!, 0.0001)
    }

    @Test
    fun authExpiredResponseIsDetectedBeforePersist() {
        assertTrue(WanxiaoCardRepository.isAuthExpiredResponse("""{"code_":"0","body":{"_result":0,"_message":"token已失效，请重新登录"}}"""))
        assertTrue(WanxiaoCardRepository.isAuthExpiredResponse("""{"code_":"401","message_":"未登录"}"""))
        assertFalse(WanxiaoCardRepository.isAuthExpiredResponse("""{"code_":"0","body":{"_result":1,"data":{"mainFare":"1"}}}"""))
    }

    // ---------- SMS pending 竞态 / 登出失效 ----------

    @Test
    fun smsTicketCommittedOrderKeepsNewestRequest() {
        val clock = FakeClock()
        val store = SmsPendingStore({ clock.now })
        val first = store.beginRequest()
        val second = store.beginRequest()
        // 后发起的请求先返回，旧的慢请求随后返回也不得覆盖
        assertTrue(store.commit(second, "13800000001", "session-2", "key-2"))
        assertFalse(store.commit(first, "13800000001", "session-1", "key-1"))
        val usable = store.usable("13800000001")!!
        assertEquals("session-2", usable.sessionId)
        assertEquals("key-2", usable.appKey)
        // 其他手机号不可用同一个 pending
        assertNull(store.usable("13800000002"))
    }

    @Test
    fun smsClearOnLogoutOrSwitchInvalidatesInFlightTickets() {
        val clock = FakeClock()
        val store = SmsPendingStore({ clock.now })
        val beforeLogout = store.beginRequest()
        store.commit(beforeLogout, "13800000001", "old-session", "old-key")
        store.clear()
        assertNull(store.usable("13800000001"))
        // 退出前已发出、退出后才返回的请求：提交必须被拒绝
        val inFlightOld = store.beginRequest()
        store.clear()
        assertFalse(store.commit(inFlightOld, "13800000001", "late-session", "late-key"))
        assertNull(store.usable("13800000001"))

        // 新会话重新发送可以使用
        val fresh = store.beginRequest()
        assertTrue(store.commit(fresh, "13800000002", "new-session", "new-key"))
        val usable = store.usable("13800000002")!!
        assertEquals("new-session", usable.sessionId)
        assertEquals("new-key", usable.appKey)
    }

    @Test
    fun smsPendingExpiresAtTtlAndRejectsNegativeAge() {
        val clock = FakeClock(10_000L)
        val store = SmsPendingStore({ clock.now }, ttlMillis = 60_000L)
        val ticket = store.beginRequest()
        assertTrue(store.commit(ticket, "13800000001", "s1", "k1"))
        clock.advance(60_000L)
        // 恰好到 TTL 仍可用；超过 1ms 即过期
        assertEquals("s1", store.usable("13800000001")?.sessionId)
        clock.advance(1L)
        assertNull(store.usable("13800000001"))
        // 系统时钟回拨（当前时间早于签发时间）不能把旧验证码当有效
        clock.now = 9_000L
        assertNull(store.usable("13800000001"))
    }

    @Test
    fun smsConcurrentRequestsCommitOnlyHighestSequence() {
        val threads = 16
        val store = SmsPendingStore()
        val pool = Executors.newFixedThreadPool(threads)
        val ready = CountDownLatch(threads)
        val go = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val committed = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val seqBySession = java.util.concurrent.ConcurrentHashMap<String, Long>()
        repeat(threads) { i ->
            pool.execute {
                try {
                    val ticket = store.beginRequest()
                    seqBySession["session-$i"] = ticket.seq
                    ready.countDown()
                    go.await(5, TimeUnit.SECONDS)
                    if (store.commit(ticket, "13800000001", "session-$i", "app-key-$i")) {
                        committed.add("session-$i")
                    }
                } finally {
                    done.countDown()
                }
            }
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS))
        go.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        pool.shutdownNow()

        val usable = store.usable("13800000001")
        assertTrue("至少最新的票据应成功提交", usable != null)
        // 最终 pending 必须是“发起最晚（seq 最大）”的那一次请求，不受线程调度与提交先后影响。
        assertTrue(committed.contains(usable!!.sessionId))
        val maxSeq = seqBySession.values.max()
        assertEquals(maxSeq, seqBySession[usable.sessionId])
        assertEquals("app-key-" + usable.sessionId.removePrefix("session-"), usable.appKey)
    }

    @Test
    fun smsSequentialOutOfOrderCommitUsesHighestTicketRegardlessOfThreadScheduling() {
        val store = SmsPendingStore()
        val tickets = (1..8).map { store.beginRequest() }
        // 以任意乱序提交：只有序号 >= 已提交最大序号才可写入
        assertTrue(store.commit(tickets[5], "13800000001", "s-5", "k-5"))
        assertFalse(store.commit(tickets[2], "13800000001", "s-2", "k-2"))
        assertFalse(store.commit(tickets[4], "13800000001", "s-4", "k-4"))
        assertTrue(store.commit(tickets[7], "13800000001", "s-7", "k-7"))
        assertFalse(store.commit(tickets[6], "13800000001", "s-6", "k-6"))
        val usable = store.usable("13800000001")!!
        assertEquals("s-7", usable.sessionId)
        assertEquals("k-7", usable.appKey)
    }

    // ---------- 倒计时跨午夜 / 退后台 ----------

    @Test
    fun cooldownDeadlineCrossesMidnightAndDoesNotDriftWithTicks() {
        val zone = ZoneId.of("Asia/Shanghai")
        val beforeMidnight = LocalDate.of(2026, 12, 19).atTime(23, 59, 30).atZone(zone).toInstant().toEpochMilli()
        val deadline = SmsCooldown.deadlineAfter(beforeMidnight, SmsCooldown.DEFAULT_SECONDS)
        assertEquals(beforeMidnight + 60_000L, deadline)

        // 起始时刻立即计算为 60s，跨过午夜仍按真实时间剩余秒数递减
        assertEquals(60, SmsCooldown.remainingSeconds(deadline, beforeMidnight))
        val afterMidnight = deadline - 59_500L // 00:00:00.5 次日
        assertEquals(60, SmsCooldown.remainingSeconds(deadline, afterMidnight))
        assertEquals(1, SmsCooldown.remainingSeconds(deadline, deadline - 1L))
        assertEquals(0, SmsCooldown.remainingSeconds(deadline, deadline))

        // 长时间后台（模拟 10 分钟没跑 tick）：不会因 tick 丢失而停留在旧秒数，按绝对时间直接归零
        assertEquals(0, SmsCooldown.remainingSeconds(deadline, afterMidnight + 10 * 60_000L))
        // 系统时钟回拨到截止时间之前也不会提前归零或为负
        assertTrue(SmsCooldown.remainingSeconds(deadline, beforeMidnight - 5_000L) in 1..120)
        assertEquals(0, SmsCooldown.remainingSeconds(deadline, deadline + 86_400_000L))
    }

    @Test
    fun cooldownHandlesZeroNegativeDurationAndRounding() {
        val now = 1_700_000_000_000L
        assertEquals(now, SmsCooldown.deadlineAfter(now, 0))
        assertEquals(now, SmsCooldown.deadlineAfter(now, -5))
        assertEquals(now + 1_000L, SmsCooldown.deadlineAfter(now, 1))
        assertEquals(0, SmsCooldown.remainingMillis(now, now + 999L))
        assertEquals(0, SmsCooldown.remainingSeconds(now, now + 1L))
        assertEquals(1, SmsCooldown.remainingSeconds(now + 1L, now))
        assertEquals(2, SmsCooldown.remainingSeconds(now + 1_001L, now))
    }

    // ---------- 2026-12 短信/登录协议字段 ----------

    @Test
    fun smsAndLoginUseCurrentWanxiaoEndpoints() {
        val authHost = "https://app.17wanxiao.com/campus/cam_iface46/"
        val fallbackHost = "https://app.59wanmei.com/campus/cam_iface46/"
        assertEquals("https://server.17wanxiao.com/campus/cam_iface46/exchangeSecretkey.action", WanxiaoCardRepository.URL_EXCHANGE_KEY)
        assertEquals("${fallbackHost}loginnew.action", WanxiaoCardRepository.URL_LOGIN)
        assertEquals("${authHost}gainMatrixCaptcha543.action", WanxiaoCardRepository.URL_SEND_SMS)
        assertEquals("${authHost}registerUsersByTelAndLoginNew.action", WanxiaoCardRepository.URL_SMS_LOGIN)
        // 发码与短信登录主端点统一到 2026-12 仍可用的 app.17wanxiao.com；旧 59wanmei 只作兜底。
        assertEquals(
            listOf(
                WanxiaoSmsEndpoint("https://app.17wanxiao.com", "https://app.17wanxiao.com/campus/cam_iface46/gainMatrixCaptcha543.action"),
                WanxiaoSmsEndpoint("https://app.59wanmei.com", "https://app.59wanmei.com/campus/cam_iface46/gainMatrixCaptcha543.action"),
            ),
            WanxiaoSmsProtocol.sendEndpoints(),
        )
        assertEquals(
            listOf(
                WanxiaoSmsEndpoint("https://app.17wanxiao.com", "https://app.17wanxiao.com/campus/cam_iface46/registerUsersByTelAndLoginNew.action"),
                WanxiaoSmsEndpoint("https://app.59wanmei.com", "https://app.59wanmei.com/campus/cam_iface46/registerUsersByTelAndLoginNew.action"),
            ),
            WanxiaoSmsProtocol.loginEndpoints(null),
        )
        assertFalse(WanxiaoCardRepository.URL_SEND_SMS.endsWith("/gainMatrixCaptcha.action"))
        assertFalse(WanxiaoCardRepository.URL_SMS_LOGIN.endsWith("/gainMatrixCaptcha.action"))
    }

    @Test
    fun smsSendPayloadMatchesCurrentCaptcha543Request() {
        val obj = parseObj(WanxiaoCardRepository.buildSmsSendPayload("123e4567-e89b-12d3-a456-426614174000", "10000000000"))
        assertEquals("registAndLogin", (obj["action"] as JsonPrimitive).content)
        assertEquals("false", (obj["confirm"] as JsonPrimitive).toString())
        assertEquals("123e4567-e89b-12d3-a456-426614174000", (obj["deviceId"] as JsonPrimitive).content)
        assertEquals("10000000000", (obj["mobile"] as JsonPrimitive).content)
        assertEquals("cam_iface46/gainMatrixCaptcha543.action", (obj["requestMethod"] as JsonPrimitive).content)
        assertEquals("sms", (obj["type"] as JsonPrimitive).content)
        assertEquals(6, obj.size)
    }

    @Test
    fun smsLoginPayloadMatchesCurrentClientMetadataAndOmitsPasswordLoginType() {
        val profile = WanxiaoSmsProtocol.deviceProfile("Pixel 8 Pro", "14", "AP2A.240805.005")
        val obj = parseObj(
            WanxiaoCardRepository.buildSmsLoginPayload(
                "123e4567-e89b-12d3-a456-426614174000",
                "10000000000",
                "123456",
                profile,
            ),
        )
        assertEquals("M002", (obj["appCode"] as JsonPrimitive).content)
        assertEquals("123e4567-e89b-12d3-a456-426614174000", (obj["deviceId"] as JsonPrimitive).content)
        assertEquals("10000000000", (obj["mobile"] as JsonPrimitive).content)
        assertEquals("123456", (obj["sms"] as JsonPrimitive).content)
        assertEquals("wifi", (obj["netWork"] as JsonPrimitive).content)
        assertEquals("tencent", (obj["qudao"] as JsonPrimitive).content)
        assertEquals("android", (obj["systemType"] as JsonPrimitive).content)
        assertEquals("Pixel_8_Pro", (obj["shebeixinghao"] as JsonPrimitive).content)
        assertEquals("Pixel_8_Pro", (obj["telephoneModel"] as JsonPrimitive).content)
        assertEquals("12", (obj["telephoneInfo"] as JsonPrimitive).content)
        assertEquals("cam_iface46/registerUsersByTelAndLoginNew.action", (obj["requestMethod"] as JsonPrimitive).content)
        assertEquals("Dalvik/2.1.0 (Linux; U; Android 14; Pixel_8_Pro Build/AP2A.240805.005)", profile.userAgent)
        assertTrue(profile.userAgent.contains(" ${(obj["shebeixinghao"] as JsonPrimitive).content} Build/"))
        assertFalse("短信登录不能携带密码登录专用的 type 字段", obj.containsKey("type"))
    }

    @Test
    fun passwordLoginPayloadCarriesCurrentChannelAndCarrier() {
        val encrypted = listOf("cipher-a", "cipher-b")
        val profile = WanxiaoSmsProtocol.deviceProfile("Pixel 8 Pro", "14", "AP2A.240805.005")
        val obj = parseObj(
            WanxiaoCardRepository.buildPasswordLoginPayload(
                "123e4567-e89b-12d3-a456-426614174000",
                "10000000000",
                encrypted,
                profile,
            ),
        )
        assertEquals("tencent", (obj["qudao"] as JsonPrimitive).content)
        assertEquals("07", (obj["yunyingshang"] as JsonPrimitive).content)
        assertEquals("1", (obj["type"] as JsonPrimitive).content)
        assertEquals("10000000000", (obj["userName"] as JsonPrimitive).content)
        assertEquals("Pixel_8_Pro", (obj["shebeixinghao"] as JsonPrimitive).content)
        assertEquals("Pixel_8_Pro", (obj["telephoneModel"] as JsonPrimitive).content)
        assertEquals("[\"cipher-a\",\"cipher-b\"]", obj["password"].toString())
        assertEquals("cam_iface46/loginnew.action", (obj["requestMethod"] as JsonPrimitive).content)
        assertFalse(obj.containsKey("sms"))
    }

    private fun assertParseFailure(block: () -> Unit) {
        try {
            block()
        } catch (e: AppError.Parse) {
            assertTrue(e.message!!.isNotBlank())
            return
        }
        throw AssertionError("预期 AppError.Parse，但调用成功返回")
    }
}
