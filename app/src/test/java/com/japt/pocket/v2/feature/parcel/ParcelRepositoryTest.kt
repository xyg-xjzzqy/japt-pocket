package com.japt.pocket.v2.feature.parcel

import com.aggapp.core.model.CodeType
import com.aggapp.core.model.IdentityCode
import com.aggapp.core.model.PickupCode
import com.aggapp.core.model.Platform
import com.aggapp.core.model.PlatformError
import com.japt.pocket.v2.domain.parcel.ParcelResult
import com.japt.pocket.v2.feature.parcel.data.ParcelRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** 仓储层测试：全部使用 FakeAdapter，验证能力边界、翻页去重、超时与错误分类；不触网、无真实凭据。 */
class ParcelRepositoryTest {

    private fun <T> ParcelResult<T>.successValue(): T {
        assertTrue("期望 Success，实际为 Failure", this is ParcelResult.Success)
        @Suppress("UNCHECKED_CAST")
        return (this as ParcelResult.Success<T>).value
    }

    private fun ParcelResult<*>.failure(): ParcelFailure {
        assertTrue("期望 Failure，实际为 Success", this is ParcelResult.Failure)
        return (this as ParcelResult.Failure).error
    }

    @Test
    fun jd_keepsCapabilityBoundaries_neverTouchesListOrFakesEmptySuccess() = runTest {
        val jd = FakeAdapter(Platform.JD)
        jd.onIdentity = { IdentityCode(Platform.JD, CodeType.BARCODE, "FIXTURE-JD-CODE", 1_000L) }
        val repo = ParcelRepository(mapOf(Platform.JD to jd))
        val cred = testCredential(Platform.JD)

        assertFalse(repo.supportsExpressList(Platform.JD))
        assertTrue(repo.supportsExpressList(Platform.PDD))
        assertEquals(listOf(Platform.JD), repo.availablePlatforms())

        val list = repo.fetchExpressList(Platform.JD, cred)
        assertEquals(ParcelErrorKind.UNSUPPORTED, list.failure().kind)
        assertTrue(list.failure().message.contains("京东"))
        assertTrue(list.failure().message.contains("身份码"))
        assertEquals("京东列表不得调用适配器", 0, jd.listCalls)

        val detail = repo.fetchDetail(Platform.JD, cred, testItem(Platform.JD, "jd-1"))
        assertEquals(ParcelErrorKind.UNSUPPORTED, detail.failure().kind)
        assertEquals(0, jd.detailCalls)

        val pickup = repo.fetchPickupCode(Platform.JD, cred, testItem(Platform.JD, "jd-1"))
        assertEquals(ParcelErrorKind.UNSUPPORTED, pickup.failure().kind)
        assertEquals(0, jd.pickupCalls)

        // 京东仍支持身份码：这是它唯一的能力入口之一。
        val identity = repo.fetchIdentityCode(Platform.JD, cred)
        val code = identity.successValue()
        assertEquals(Platform.JD, code.platform)
        assertEquals("FIXTURE-JD-CODE", code.content)
        assertEquals(1, jd.identityCalls)
    }

    @Test
    fun jd_stillWorksForAliveCheck_evenThoughListIsUnsupported() = runTest {
        val jd = FakeAdapter(Platform.JD)
        val repo = ParcelRepository(mapOf(Platform.JD to jd))
        val cred = testCredential(Platform.JD)
        jd.onAlive = { true }
        assertTrue(repo.checkAlive(Platform.JD, cred).successValue())
        jd.onAlive = { false }
        assertFalse(repo.checkAlive(Platform.JD, cred).successValue())
        assertEquals(2, jd.aliveCalls)
        assertEquals("健康检查不应触发列表", 0, jd.listCalls)
    }

    @Test
    fun availablePlatforms_keepFixedOrderAndSkipMissing() {
        val repo = ParcelRepository(
            mapOf(
                Platform.SF to FakeAdapter(Platform.SF),
                Platform.PDD to FakeAdapter(Platform.PDD),
            ),
        )
        assertEquals(listOf(Platform.PDD, Platform.SF), repo.availablePlatforms())
        assertNull(repo.availablePlatforms().firstOrNull { it == Platform.JD })
    }

    @Test
    fun missingAdapter_returnsUnsupportedInsteadOfCrashing() = runTest {
        val repo = ParcelRepository(emptyMap<Platform, com.aggapp.platform.api.PlatformAdapter>())
        val result = repo.fetchExpressList(Platform.PDD, testCredential(Platform.PDD))
        assertEquals(ParcelErrorKind.UNSUPPORTED, result.failure().kind)
        assertTrue(result.failure().message.isNotBlank())
    }

    @Test
    fun pdd_aggregatesPages_dedupesRepeatedItems_andSanitizesMaskedCode() = runTest {
        val pdd = FakeAdapter(Platform.PDD)
        pdd.onList = { _, page ->
            when (page) {
                1 -> (1..20).map { i ->
                    testItem(Platform.PDD, id = "p$i", pickupCode = if (i == 1) "***" else null)
                }
                // 第二页：2 条新数据 + 1 条与第一页重复（同平台同运单）
                2 -> listOf(
                    testItem(Platform.PDD, id = "p21"),
                    testItem(Platform.PDD, id = "p20-dup", trackingNo = "WAY-p20", pickupCode = "9-9-9"),
                    testItem(Platform.PDD, id = "p22"),
                )
                else -> throw AssertionError("不应请求第 $page 页")
            }
        }
        val repo = ParcelRepository(mapOf(Platform.PDD to pdd))
        val items = repo.fetchExpressList(Platform.PDD, testCredential(Platform.PDD)).successValue()

        assertEquals(22, items.size)
        assertEquals("第一页 20 条 + 第二页 2 条新数据，重复运单不重复计数", 2, pdd.listCalls)
        assertEquals((1..22).map { "p$it" }.toSet(), items.map { it.id }.toSet())
        val firstSeen = items.first { it.id == "p20" }
        assertEquals("重复运单保留先到的条目，不重复出现", "WAY-p20", firstSeen.trackingNo)
        assertFalse(items.any { it.id == "p20-dup" })
        assertNull("脱敏占位不是取件码", items.first { it.id == "p1" }.pickupCode)
        assertTrue(items.all { it.platform == Platform.PDD })
    }

    @Test
    fun taobao_stopsWhenBackendRepeatsSamePage() = runTest {
        val taobao = FakeAdapter(Platform.TAOBAO)
        val page = (1..10).map { testItem(Platform.TAOBAO, id = "t$it") }
        // 模拟后端忽略 page 参数：永远返回同一页。
        taobao.onList = { _, _ -> page }
        val repo = ParcelRepository(mapOf(Platform.TAOBAO to taobao))
        val items = repo.fetchExpressList(Platform.TAOBAO, testCredential(Platform.TAOBAO)).successValue()
        assertEquals(10, items.size)
        assertEquals("第二页没有新增即停止，不空翻 20 页", 2, taobao.listCalls)
    }

    @Test
    fun taobao_dedupesSameTrackingWithinPage_andKeepsDifferentParcels() = runTest {
        val taobao = FakeAdapter(Platform.TAOBAO)
        taobao.onList = { _, _ ->
            listOf(
                testItem(Platform.TAOBAO, id = "a", trackingNo = "JT1"),
                testItem(Platform.TAOBAO, id = "b", trackingNo = "JT1", pickupCode = "3-1-8"),
                testItem(Platform.TAOBAO, id = "c", trackingNo = "JT2"),
            )
        }
        val repo = ParcelRepository(mapOf(Platform.TAOBAO to taobao))
        val items = repo.fetchExpressList(Platform.TAOBAO, testCredential(Platform.TAOBAO)).successValue()
        assertEquals("同运单重复项先去重（先到者保留），不同运单保留", 2, items.size)
        assertEquals(listOf("a", "c"), items.map { it.id })
        assertTrue(items.all { it.platform == Platform.TAOBAO })
    }

    @Test
    fun normalize_fillsPlatformAndDropsMaskedPickupCode() = runTest {
        val pdd = FakeAdapter(Platform.PDD)
        pdd.onList = { _, _ ->
            listOf(
                // 适配器返回了错误的平台标注和半脱敏取件码。
                testItem(Platform.SF, id = "x1", trackingNo = "NO-1", pickupCode = "12***78"),
                testItem(Platform.SF, id = "x2", trackingNo = "NO-2", pickupCode = " 7-1-2 "),
            )
        }
        val repo = ParcelRepository(mapOf(Platform.PDD to pdd))
        val items = repo.fetchExpressList(Platform.PDD, testCredential(Platform.PDD)).successValue()
        assertEquals(2, items.size)
        assertTrue(items.all { it.platform == Platform.PDD })
        val byId = items.associateBy { it.id }
        assertNull(byId.getValue("x1").pickupCode)
        assertEquals("7-1-2", byId.getValue("x2").pickupCode)
    }

    @Test
    fun sf_bestEffortDetailAndPickupReturnNullAsSuccess_andIdentityStillWorks() = runTest {
        val sf = FakeAdapter(Platform.SF)
        sf.onList = { _, _ -> listOf(testItem(Platform.SF, id = "s1", trackingNo = null)) }
        sf.onDetail = { _, _ -> null }
        sf.onPickup = { _, _ -> null }
        sf.onIdentity = { IdentityCode(Platform.SF, CodeType.QR, "FIXTURE-SF-QR", null) }
        val repo = ParcelRepository(mapOf(Platform.SF to sf))
        val cred = testCredential(Platform.SF)

        val items = repo.fetchExpressList(Platform.SF, cred).successValue()
        assertEquals(1, items.size)
        assertNull("顺丰校园件可无运单号", items.single().trackingNo)

        val detail = repo.fetchDetail(Platform.SF, cred, items.single())
        assertNull("null 详情是成功值，由 UI 回退摘要", detail.successValue())
        assertEquals(1, sf.detailCalls)

        val pickup = repo.fetchPickupCode(Platform.SF, cred, items.single())
        assertNull(pickup.successValue())
        assertEquals(1, sf.pickupCalls)

        val identity = repo.fetchIdentityCode(Platform.SF, cred).successValue()
        assertEquals("FIXTURE-SF-QR", identity.content)
        assertNull(identity.expireAt)
    }

    @Test
    fun pickupCode_maskedOrBlankIsTreatedAsNoCode() = runTest {
        val pdd = FakeAdapter(Platform.PDD)
        val repo = ParcelRepository(mapOf(Platform.PDD to pdd))
        val cred = testCredential(Platform.PDD)
        val item = testItem(Platform.PDD, "p1")

        pdd.onPickup = { _, id -> PickupCode(id, Platform.PDD, "***") }
        assertNull(repo.fetchPickupCode(Platform.PDD, cred, item).successValue())
        pdd.onPickup = { _, id -> PickupCode(id, Platform.PDD, "   ") }
        assertNull(repo.fetchPickupCode(Platform.PDD, cred, item).successValue())
        pdd.onPickup = { _, id -> PickupCode(id, Platform.PDD, " 5-1-203 ", qrContent = "qr-fixture") }
        val value = repo.fetchPickupCode(Platform.PDD, cred, item).successValue()
        assertNotNull(value)
        assertEquals("qr-fixture", value?.qrContent)
        assertEquals("5-1-203", ParcelPickupPolicy.usableCode(value?.code))
        assertEquals(3, pdd.pickupCalls)
    }

    @Test
    fun unusableCredential_failsFastWithNeedReloginWithoutCallingAdapter() = runTest {
        val pdd = FakeAdapter(Platform.PDD)
        pdd.onList = { _, _ -> throw AssertionError("不可用凭据不应调用适配器") }
        val repo = ParcelRepository(mapOf(Platform.PDD to pdd))

        val wrongPlatform = repo.fetchExpressList(Platform.PDD, testCredential(Platform.TAOBAO))
        assertEquals(ParcelErrorKind.NEED_RELOGIN, wrongPlatform.failure().kind)
        assertEquals("登录已失效，请重新登录", wrongPlatform.failure().message)

        val blankToken = repo.fetchExpressList(Platform.PDD, testCredential(Platform.PDD, token = "   "))
        assertEquals(ParcelErrorKind.NEED_RELOGIN, blankToken.failure().kind)

        val detail = repo.fetchDetail(Platform.PDD, testCredential(Platform.TAOBAO), testItem(Platform.PDD, "p1"))
        assertEquals(ParcelErrorKind.NEED_RELOGIN, detail.failure().kind)

        val identity = repo.fetchIdentityCode(Platform.PDD, testCredential(Platform.TAOBAO))
        assertEquals(ParcelErrorKind.NEED_RELOGIN, identity.failure().kind)

        assertEquals(0, pdd.listCalls)
        assertEquals(0, pdd.detailCalls)
        assertEquals(0, pdd.identityCalls)
    }

    @Test
    fun adapterExceptions_areClassifiedWithoutLeakingRawMessage() = runTest {
        val pdd = FakeAdapter(Platform.PDD)
        val taobao = FakeAdapter(Platform.TAOBAO)
        val sf = FakeAdapter(Platform.SF)
        val repo = ParcelRepository(
            mapOf(Platform.PDD to pdd, Platform.TAOBAO to taobao, Platform.SF to sf),
        )

        pdd.onList = { _, _ -> throw PlatformError.ParseFailed(Platform.PDD, "token=SECRET-LEAK unexpected body") }
        val parse = repo.fetchExpressList(Platform.PDD, testCredential(Platform.PDD)).failure()
        assertEquals(ParcelErrorKind.PARSE_FAILED, parse.kind)
        assertTrue(parse.message.contains("接口可能已更新"))
        assertFalse(parse.message.contains("SECRET-LEAK"))
        assertFalse(parse.message.contains("token"))

        taobao.onList = { _, _ -> throw PlatformError.RateLimited(Platform.TAOBAO) }
        val rate = repo.fetchExpressList(Platform.TAOBAO, testCredential(Platform.TAOBAO)).failure()
        assertEquals(ParcelErrorKind.RATE_LIMITED, rate.kind)
        assertEquals(60_000L, rate.retryAfterMillis)
        assertTrue(rate.message.contains("频繁"))

        sf.onIdentity = { throw PlatformError.NeedActivate(Platform.SF, "cookie=SECRET-LEAK") }
        val activate = repo.fetchIdentityCode(Platform.SF, testCredential(Platform.SF)).failure()
        assertEquals(ParcelErrorKind.NEED_ACTIVATE, activate.kind)
        assertTrue(activate.message.contains("未激活"))
        assertFalse(activate.message.contains("SECRET-LEAK"))

        pdd.onDetail = { _, _ -> throw IOException("Authorization: Bearer SECRET-LEAK") }
        val network = repo.fetchDetail(Platform.PDD, testCredential(Platform.PDD), testItem(Platform.PDD, "p1")).failure()
        assertEquals(ParcelErrorKind.NETWORK, network.kind)
        assertTrue(network.message.contains("网络"))
        assertFalse(network.message.contains("SECRET-LEAK"))
    }

    @Test
    fun pddList_uses120SecondBudget_andTimesOutAsFriendlyFailure() = runTest {
        assertEquals(120_000L, ParcelTimeouts.list(Platform.PDD))
        assertEquals(30_000L, ParcelTimeouts.list(Platform.TAOBAO))
        assertEquals(30_000L, ParcelTimeouts.list(Platform.SF))

        val pdd = FakeAdapter(Platform.PDD)
        pdd.onList = { _, _ ->
            delay(180_000L)
            emptyList()
        }
        val repo = ParcelRepository(mapOf(Platform.PDD to pdd))
        val startedAt = currentTime
        val result = repo.fetchExpressList(Platform.PDD, testCredential(Platform.PDD))
        val error = result.failure()
        assertEquals(ParcelErrorKind.TIMEOUT, error.kind)
        assertTrue(error.message.contains("超时"))
        assertEquals("PDD 最多 50 页、含翻页/双源间隔需要 120s 预算", 120_000L, currentTime - startedAt)
        assertEquals(1, pdd.listCalls)
    }

    @Test
    fun otherPlatform_timeoutIs30Seconds_andSlowPddWithinBudgetSucceeds() = runTest {
        val taobao = FakeAdapter(Platform.TAOBAO)
        taobao.onList = { _, _ ->
            delay(40_000L)
            emptyList()
        }
        val repo = ParcelRepository(mapOf(Platform.TAOBAO to taobao))
        val failed = repo.fetchExpressList(Platform.TAOBAO, testCredential(Platform.TAOBAO))
        assertEquals(ParcelErrorKind.TIMEOUT, failed.failure().kind)
        assertEquals(30_000L, currentTime)

        // PDD 单页耗时 12s（>10s 旧预算）仍应在 120s 多页预算内成功。
        val pdd = FakeAdapter(Platform.PDD)
        pdd.onList = { _, page ->
            if (page == 1) {
                delay(12_000L)
                (1..20).map { testItem(Platform.PDD, id = "p$it") }
            } else {
                emptyList()
            }
        }
        val pddRepo = ParcelRepository(mapOf(Platform.PDD to pdd))
        val items = pddRepo.fetchExpressList(Platform.PDD, testCredential(Platform.PDD)).successValue()
        assertEquals(20, items.size)
        assertEquals(2, pdd.listCalls)
    }

    @Test
    fun checkAlive_distinguishesInvalidSessionFromCheckFailure() = runTest {
        val pdd = FakeAdapter(Platform.PDD)
        val repo = ParcelRepository(mapOf(Platform.PDD to pdd))
        val cred = testCredential(Platform.PDD)

        pdd.onAlive = { true }
        assertTrue(repo.checkAlive(Platform.PDD, cred).successValue())

        pdd.onAlive = { throw PlatformError.NeedRelogin(Platform.PDD) }
        assertFalse("NeedRelogin 视为确定失效", repo.checkAlive(Platform.PDD, cred).successValue())

        pdd.onAlive = { throw PlatformError.NetworkError(Platform.PDD, IOException("offline")) }
        val network = repo.checkAlive(Platform.PDD, cred)
        assertEquals(ParcelErrorKind.NETWORK, network.failure().kind)

        pdd.onAlive = { delay(30_000L); true }
        val timeout = repo.checkAlive(Platform.PDD, cred)
        assertEquals(ParcelErrorKind.TIMEOUT, timeout.failure().kind)
        assertEquals(4, pdd.aliveCalls)
    }
}
