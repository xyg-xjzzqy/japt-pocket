package com.japt.pocket.v2.data.qzxy

import android.content.Context
import com.japt.pocket.v2.core.crypto.TextCipher
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.db.EncryptedCacheDao
import com.japt.pocket.v2.data.db.EncryptedCacheEntity
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 趣智钱包/账单刷新：失败不得伪装成空数据覆盖旧缓存，显式空结果才允许清空，取消与重登必须中止提交。
 */
class QzxyRepositoryRefreshTest {

    private companion object {
        const val WALLET_KEY = "qzxy_wallet_v1"
        const val WALLET_PATH = "/account/wallet"
        const val CAMPUS_PATH = "/settlement/campus/userInfo"
        const val USE_CODE_PATH = "/account/useCode/new"
        const val BILLS_PATH = "/order/query/account/bill/list"
    }

    private class FakeCipher : TextCipher {
        override fun encrypt(plainText: String): String = "ENC:$plainText"

        override fun decrypt(cipherText: String): String? =
            if (cipherText.startsWith("ENC:")) cipherText.removePrefix("ENC:") else null
    }

    private class InMemoryCacheDao : EncryptedCacheDao {
        private val map = MutableStateFlow<Map<String, EncryptedCacheEntity>>(emptyMap())

        override fun observe(key: String): Flow<EncryptedCacheEntity?> = map.map { it[key] }

        override suspend fun get(key: String): EncryptedCacheEntity? = map.value[key]

        override suspend fun upsert(entity: EncryptedCacheEntity) {
            map.value = map.value + (entity.cacheKey to entity)
        }

        override suspend fun delete(key: String) {
            map.value = map.value - key
        }

        override suspend fun deleteByOwner(ownerAuth: String) {
            map.value = map.value.filterValues { it.ownerAuth != ownerAuth }
        }

        override suspend fun deleteAll() {
            map.value = emptyMap()
        }

        override fun observeCount(): Flow<Int> = map.map { it.size }
    }

    private class Fixture(handler: (Request) -> Response) {
        private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true; isLenient = true }
        private val session = QzxySession(
            loginCode = "login-A",
            userId = "user-A",
            accountId = "account-A",
            projectId = "project-A",
            telephone = "13800000000",
            displayName = "账号A",
        )
        private val sessionRaw = json.encodeToString(session)
        val tokenStore = mockk<TokenStore>(relaxed = true).also { store ->
            every { store.getSecret("qzxy_session_json") } returns sessionRaw
        }
        val context = mockk<Context>(relaxed = true).also { ctx ->
            every { ctx.getSystemService(any<String>()) } returns null
        }
        val cacheStore = EncryptedCacheStore(InMemoryCacheDao(), FakeCipher(), Json { encodeDefaults = true; ignoreUnknownKeys = true })
        val old = QzxyWalletSnapshot(
            walletYuan = 50.0,
            campusCardYuan = 10.0,
            campusSigned = true,
            useCode = QzxyUseCode(
                useCode = "OLD-CODE",
                enabled = true,
                startTime = "2026-11-01",
                canResetToday = true,
                resetReason = "",
            ),
            bills = listOf(
                QzxyBillItem(
                    orderId = "old-order",
                    consumeDate = "2026-11-20 12:00:00",
                    consumeMoneyYuan = "4.50",
                    description = "旧账单",
                ),
            ),
            ownerKey = session.cacheOwnerKey(),
        )
        val http: OkHttpClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()
        val repo = QzxyRepository(
            context = context,
            http = http,
            tokenStore = tokenStore,
            cacheStore = cacheStore,
        )

        init {
            runBlocking { cacheStore.put(WALLET_KEY, null, old, QzxyWalletSnapshot.serializer()) }
        }

        suspend fun stored(): QzxyWalletSnapshot? =
            cacheStore.get(WALLET_KEY, QzxyWalletSnapshot.serializer())?.value
    }

    private fun json(request: Request, body: String, code: Int = 200): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "ERR")
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()

    private fun allSuccessHandler(
        wallet: String = """{"success":true,"data":{"money":66.6}}""",
        campus: String = """{"success":true,"data":{"signStatus":1,"amount":25.5}}""",
        useCode: String = """{"success":true,"data":{"useCode":"NEWCODE1","useCodeStatus":1,"useCodeStartTime":"2026-12-01","resetAvailability":1,"resetAvailabilityWarMark":"明天可重置"}}""",
        bills: (Request, Int) -> Response = { req, _ ->
            json(
                req,
                """{"success":true,"data":[{"consumeBillDTO":{"orderId":"new-order","consumeDate":"2026-12-20 09:00:00","consumeMoney":"2.50","description":"新账单"}}]}""",
            )
        },
    ): (Request) -> Response {
        val billCall = AtomicInteger(0)
        return { req ->
            when (req.url.encodedPath) {
                WALLET_PATH -> json(req, wallet)
                CAMPUS_PATH -> json(req, campus)
                USE_CODE_PATH -> json(req, useCode)
                BILLS_PATH -> bills(req, billCall.incrementAndGet())
                else -> error("unexpected path ${req.url.encodedPath}")
            }
        }
    }

    @Test
    fun networkFailureRetainsOldSnapshotAndReportsNetworkError() = runBlocking {
        val f = Fixture { throw IOException("offline") }

        val error = runCatching { f.repo.refreshWalletAndBills() }.exceptionOrNull()

        assertTrue("expected AppError.Network, got $error", error is AppError.Network)
        assertEquals(f.old, f.stored())
    }

    @Test
    fun walletBusinessFailureKeepsOldBalanceWhileSuccessfulSectionsUpdateAndReportsError() = runBlocking {
        val f = Fixture(
            allSuccessHandler(
                wallet = """{"success":false,"errorCode":500,"errorMessage":"余额查询失败"}""",
            ),
        )

        val error = runCatching { f.repo.refreshWalletAndBills() }.exceptionOrNull()

        assertTrue("expected AppError.Business, got $error", error is AppError.Business)
        assertEquals("余额查询失败", error?.message)
        val after = f.stored()!!
        assertEquals("failed wallet must keep old balance", 50.0, after.walletYuan!!, 0.0)
        assertEquals("successful campus section must update", 25.5, after.campusCardYuan!!, 0.0)
        assertTrue(after.campusSigned)
        assertEquals("NEWCODE1", after.useCode?.useCode)
        assertEquals(true, after.useCode?.enabled)
        assertEquals(true, after.useCode?.canResetToday)
        assertEquals("明天可重置", after.useCode?.resetReason)
        assertEquals(
            listOf(QzxyBillItem("new-order", "2026-12-20 09:00:00", "2.50", "新账单")),
            after.bills,
        )
        assertEquals(f.old.ownerKey, after.ownerKey)
    }

    @Test
    fun nonJsonParseFailureRetainsOldSnapshotAndReportsParseError() = runBlocking {
        val f = Fixture { req -> json(req, "<html>gateway timeout</html>") }

        val error = runCatching { f.repo.refreshWalletAndBills() }.exceptionOrNull()

        assertTrue("expected AppError.Parse, got $error", error is AppError.Parse)
        assertEquals(f.old, f.stored())
    }

    @Test
    fun malformedWalletFieldIsParseFailureNotExplicitEmpty() = runBlocking {
        val f = Fixture(
            allSuccessHandler(
                wallet = """{"success":true,"data":{"money":"not-a-number"}}""",
                campus = """{"success":true,"data":null}""",
                useCode = """{"success":true,"data":null}""",
                bills = { req, _ -> json(req, """{"success":true,"data":[]}""") },
            ),
        )

        val error = runCatching { f.repo.refreshWalletAndBills() }.exceptionOrNull()

        assertTrue("expected AppError.Parse, got $error", error is AppError.Parse)
        val after = f.stored()!!
        assertEquals("malformed wallet must keep old balance", 50.0, after.walletYuan!!, 0.0)
        assertNull(after.campusCardYuan)
        assertEquals(false, after.campusSigned)
        assertNull(after.useCode)
        assertTrue(after.bills.isEmpty())
    }

    @Test
    fun walletObjectWithoutAmountFieldsIsParseFailureAndKeepsOldBalance() = runBlocking {
        val f = Fixture(
            allSuccessHandler(
                wallet = """{"success":true,"data":{}}""",
                campus = """{"success":true,"data":null}""",
                useCode = """{"success":true,"data":null}""",
                bills = { req, _ -> json(req, """{"success":true,"data":[]}""") },
            ),
        )

        val error = runCatching { f.repo.refreshWalletAndBills() }.exceptionOrNull()

        assertTrue("expected AppError.Parse, got $error", error is AppError.Parse)
        val after = f.stored()!!
        assertEquals("missing wallet amounts must keep old balance", 50.0, after.walletYuan!!, 0.0)
        assertNull(after.campusCardYuan)
        assertNull(after.useCode)
    }

    @Test
    fun signedCampusCardWithoutAmountIsParseFailureAndKeepsOldCampusFields() = runBlocking {
        val f = Fixture(
            allSuccessHandler(
                wallet = """{"success":true,"data":{"money":88.8}}""",
                campus = """{"success":true,"data":{"signStatus":1}}""",
            ),
        )

        val error = runCatching { f.repo.refreshWalletAndBills() }.exceptionOrNull()

        assertTrue("expected AppError.Parse, got $error", error is AppError.Parse)
        val after = f.stored()!!
        assertEquals("missing signed amount must keep old card balance", 10.0, after.campusCardYuan!!, 0.0)
        assertTrue("missing signed amount must keep old sign state", after.campusSigned)
        assertEquals("successful wallet still updates", 88.8, after.walletYuan!!, 0.0)
    }

    @Test
    fun campusObjectWithoutSignStatusIsParseFailureAndKeepsOldCampusFields() = runBlocking {
        val f = Fixture(
            allSuccessHandler(
                wallet = """{"success":true,"data":{"money":88.8}}""",
                campus = """{"success":true,"data":{}}""",
            ),
        )

        val error = runCatching { f.repo.refreshWalletAndBills() }.exceptionOrNull()

        assertTrue("expected AppError.Parse, got $error", error is AppError.Parse)
        val after = f.stored()!!
        assertEquals("missing signStatus must keep old card balance", 10.0, after.campusCardYuan!!, 0.0)
        assertTrue("missing signStatus must keep old sign state", after.campusSigned)
        assertEquals("successful wallet still updates", 88.8, after.walletYuan!!, 0.0)
        assertEquals("successful use code still updates", "NEWCODE1", after.useCode?.useCode)
        assertEquals("successful bills still update", "new-order", after.bills.single().orderId)
    }

    @Test
    fun httpServerFailureIsReportedAndDoesNotClearWallet() = runBlocking {
        val billCall = AtomicInteger(0)
        val f = Fixture { req ->
            when (req.url.encodedPath) {
                WALLET_PATH -> json(req, """{"success":false,"errorMessage":"boom"}""", code = 500)
                CAMPUS_PATH -> json(req, """{"success":true,"data":null}""")
                USE_CODE_PATH -> json(req, """{"success":true,"data":null}""")
                BILLS_PATH -> {
                    billCall.incrementAndGet()
                    json(req, """{"success":true,"data":[]}""")
                }
                else -> error("unexpected path ${req.url.encodedPath}")
            }
        }

        val error = runCatching { f.repo.refreshWalletAndBills() }.exceptionOrNull()

        assertTrue("expected AppError.Server, got $error", error is AppError.Server)
        assertEquals(500, (error as AppError.Server).code)
        val after = f.stored()!!
        assertEquals("failed wallet must keep old balance", 50.0, after.walletYuan!!, 0.0)
        assertNull(after.campusCardYuan)
        assertEquals(false, after.campusSigned)
        assertNull(after.useCode)
        assertTrue(after.bills.isEmpty())
    }

    @Test
    fun reloginFailureLeavesCacheUntouchedAndPropagatesReLoginRequired() = runBlocking {
        val calls = mutableListOf<String>()
        val f = Fixture { req ->
            calls += req.url.encodedPath
            when (req.url.encodedPath) {
                WALLET_PATH -> json(req, """{"success":false,"errorCode":401,"errorMessage":"token已过期，请重新登录"}""")
                else -> error("after re-login failure no further subrequest should run")
            }
        }

        val error = runCatching { f.repo.refreshWalletAndBills() }.exceptionOrNull()

        assertTrue("expected AppError.ReLoginRequired, got $error", error is AppError.ReLoginRequired)
        assertEquals(listOf(WALLET_PATH), calls)
        assertEquals("re-login must not overwrite or clear old cache", f.old, f.stored())
    }

    @Test
    fun explicitEmptySuccessesReplaceOnlyTheirOwnFields() = runBlocking {
        val f = Fixture(
            allSuccessHandler(
                wallet = """{"success":true,"data":{"money":null,"accountRealMoney":null}}""",
                campus = """{"success":true,"data":null}""",
                useCode = """{"success":true,"data":null}""",
                bills = { req, _ -> json(req, """{"success":true,"data":[]}""") },
            ),
        )

        val result = f.repo.refreshWalletAndBills()

        assertNull(result.walletYuan)
        assertNull(result.campusCardYuan)
        assertEquals(false, result.campusSigned)
        assertNull(result.useCode)
        assertTrue(result.bills.isEmpty())
        assertEquals(f.old.ownerKey, result.ownerKey)
        assertEquals(result, f.stored())
    }

    @Test
    fun unsupportedCampusPaymentConfigClearsOnlyCardAndDoesNotFailRefresh() = runBlocking {
        val f = Fixture(
            allSuccessHandler(
                wallet = """{"success":true,"data":{"money":88.8}}""",
                // 即使响应夹带旧 data，也必须按能力缺失清除一卡通展示。
                campus = """{"success":false,"errorCode":12,"errorMessage":"无效支付配置","data":{"signStatus":1,"amount":"16.76"}}""",
            ),
        )

        val result = f.repo.refreshWalletAndBills()

        assertEquals("真实趣智钱包余额必须正常更新并显示", 88.8, result.walletYuan!!, 0.0)
        assertNull("未接入一卡通时应清除旧余额", result.campusCardYuan)
        assertEquals(false, result.campusSigned)
        assertEquals("独立的使用码刷新不受影响", "NEWCODE1", result.useCode?.useCode)
        assertEquals("独立的账单刷新不受影响", "new-order", result.bills.single().orderId)
        assertEquals(result, f.stored())
    }

    @Test
    fun unsupportedCampusPaymentConfigDoesNotMaskWalletFailure() = runBlocking {
        val f = Fixture(
            allSuccessHandler(
                wallet = """{"success":false,"errorCode":500,"errorMessage":"余额查询失败"}""",
                campus = """{"success":false,"errorCode":12,"errorMessage":"无效支付配置"}""",
            ),
        )

        val error = runCatching { f.repo.refreshWalletAndBills() }.exceptionOrNull()

        assertTrue("expected AppError.Business, got $error", error is AppError.Business)
        assertEquals("余额查询失败", error?.message)
        val after = f.stored()!!
        assertEquals("失败的钱包必须保留旧余额", 50.0, after.walletYuan!!, 0.0)
        assertNull(after.campusCardYuan)
        assertEquals(false, after.campusSigned)
        assertEquals("NEWCODE1", after.useCode?.useCode)
        assertEquals("new-order", after.bills.single().orderId)
    }

    @Test
    fun otherCampusBusinessFailureStillReportsErrorAndKeepsOldCard() = runBlocking {
        val f = Fixture(
            allSuccessHandler(
                wallet = """{"success":true,"data":{"money":88.8}}""",
                campus = """{"success":false,"errorCode":12,"errorMessage":"服务暂时不可用"}""",
            ),
        )

        val error = runCatching { f.repo.refreshWalletAndBills() }.exceptionOrNull()

        assertTrue("expected AppError.Business, got $error", error is AppError.Business)
        assertEquals("服务暂时不可用", error?.message)
        val after = f.stored()!!
        assertEquals(88.8, after.walletYuan!!, 0.0)
        assertEquals("非配置缺失错误不能清除旧的一卡通余额", 10.0, after.campusCardYuan!!, 0.0)
        assertTrue("非配置缺失错误不能清除旧签约态", after.campusSigned)
        assertEquals("NEWCODE1", after.useCode?.useCode)
        assertEquals("new-order", after.bills.single().orderId)
    }

    @Test
    fun unsupportedCampusPaymentClassifierRequiresExactBusinessCondition() {
        fun recognized(raw: String): Boolean =
            QzxyRepository.isUnsupportedCampusPayment(Json.parseToJsonElement(raw).jsonObject)

        assertTrue(recognized("""{"success":false,"errorCode":12,"errorMessage":"无效支付配置"}"""))
        assertTrue(recognized("""{"success":false,"errorCode":"12","displayMessage":" 无效支付配置 "}"""))
        assertFalse(recognized("""{"success":true,"errorCode":12,"errorMessage":"无效支付配置"}"""))
        assertFalse(recognized("""{"success":false,"errorCode":13,"errorMessage":"无效支付配置"}"""))
        assertFalse(recognized("""{"success":false,"errorCode":12,"errorMessage":"服务器内部错误"}"""))
        assertFalse(recognized("""{"success":false,"errorCode":12}"""))
    }

    @Test
    fun partialBillsFailureKeepsOldBillsAndUpdatesOtherFieldsAndReportsError() = runBlocking {
        val billCall = AtomicInteger(0)
        val f = Fixture(
            allSuccessHandler(
                wallet = """{"success":true,"data":{"money":77.7}}""",
                campus = """{"success":true,"data":{"signStatus":0}}""",
                useCode = """{"success":true,"data":{"useCode":"NEWCODE2","useCodeStatus":0,"useCodeStartTime":"","resetAvailability":0,"resetAvailabilityWarMark":""}}""",
                bills = { req, _ ->
                    if (billCall.incrementAndGet() == 1) {
                        json(req, """{"success":false,"errorMessage":"账单服务繁忙"}""", code = 500)
                    } else {
                        json(req, """{"success":true,"data":[]}""")
                    }
                },
            ),
        )

        val error = runCatching { f.repo.refreshWalletAndBills() }.exceptionOrNull()

        assertTrue("expected AppError.Server, got $error", error is AppError.Server)
        assertEquals(2, billCall.get())
        val after = f.stored()!!
        assertEquals("successful wallet must update", 77.7, after.walletYuan!!, 0.0)
        assertEquals(false, after.campusSigned)
        assertNull(after.campusCardYuan)
        assertEquals("NEWCODE2", after.useCode?.useCode)
        assertEquals("one failed month must keep the whole old bill list", f.old.bills, after.bills)
    }

    @Test
    fun cancellationDuringInFlightRequestPropagatesAndDoesNotWriteCache() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val f = Fixture { req ->
            when (req.url.encodedPath) {
                WALLET_PATH -> {
                    entered.countDown()
                    assertTrue("test did not release wallet request", release.await(5, TimeUnit.SECONDS))
                    json(req, """{"success":true,"data":{"money":99.9}}""")
                }
                CAMPUS_PATH -> json(req, """{"success":true,"data":null}""")
                USE_CODE_PATH -> json(req, """{"success":true,"data":null}""")
                BILLS_PATH -> json(req, """{"success":true,"data":[]}""")
                else -> error("unexpected path ${req.url.encodedPath}")
            }
        }
        val pending = async(Dispatchers.IO) { f.repo.refreshWalletAndBills() }
        try {
            assertTrue("wallet request never started", entered.await(5, TimeUnit.SECONDS))
            pending.cancel()
            release.countDown()
            val error = runCatching { withTimeout(5_000) { pending.await() } }.exceptionOrNull()
            assertTrue("expected CancellationException, got $error", error is CancellationException)
        } finally {
            release.countDown()
        }
        assertEquals("cancelled refresh must not write cache", f.old, f.stored())
    }

    @Test
    fun logoutDuringInFlightRequestCancelsAndDoesNotWriteCache() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val f = Fixture { req ->
            when (req.url.encodedPath) {
                WALLET_PATH -> {
                    entered.countDown()
                    assertTrue("test did not release wallet request", release.await(5, TimeUnit.SECONDS))
                    json(req, """{"success":true,"data":{"money":99.9}}""")
                }
                else -> error("stale request should not proceed after logout")
            }
        }
        val pending = async(Dispatchers.IO) { f.repo.refreshWalletAndBills() }
        try {
            assertTrue("wallet request never started", entered.await(5, TimeUnit.SECONDS))
            f.repo.invalidateSessionNow()
            release.countDown()
            val error = runCatching { withTimeout(5_000) { pending.await() } }.exceptionOrNull()
            assertTrue("expected CancellationException, got $error", error is CancellationException)
        } finally {
            release.countDown()
        }
        assertEquals("stale account response must not overwrite cache", f.old, f.stored())
    }
}
