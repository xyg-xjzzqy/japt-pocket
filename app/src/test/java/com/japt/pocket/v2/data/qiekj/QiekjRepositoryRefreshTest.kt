package com.japt.pocket.v2.data.qiekj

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
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 胖乖仪表盘刷新：签到/订单/设备各自以明确成功为准，失败保留旧缓存并向调用方报错，取消不落盘。
 */
class QiekjRepositoryRefreshTest {

    private companion object {
        const val CACHE_KEY = "qiekj_dashboard_v1"
        const val INFO_PATH = "/user/info"
        const val BALANCE_PATH = "/user/balance"
        const val SIGN_PATH = "/signin/todaySignIn"
        const val DEVICES_PATH = "/goods/latestUsed"
        const val ORDERS_PATH = "/order/list"

        const val INFO_OK = """{"code":0,"success":true,"data":{"userName":"新名","phone":"13900000000","campusName":"新校"}}"""
        const val BALANCE_OK = """{"code":0,"success":true,"data":{"balance":"66.60","tokenCoin":"8.80","integral":"200"}}"""
        const val SIGN_OK = """{"code":0,"success":true,"data":{"isSignIn":true}}"""
        const val DEVICES_OK = """{"code":0,"success":true,"data":[{"goodsId":"dev-new","goodsName":"新设备","categoryCode":"04"}]}"""
        const val ORDERS_OK = """{"code":0,"success":true,"data":{"list":[{"id":"ord-new","orderNo":"ORD-NEW","machineName":"新机","payPrice":"2.50"}],"total":1}}"""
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

    private fun newCacheStore(): EncryptedCacheStore =
        EncryptedCacheStore(InMemoryCacheDao(), FakeCipher(), Json { ignoreUnknownKeys = true })

    private fun mockTokenStore(token: String): TokenStore {
        val secrets = ConcurrentHashMap<String, String>()
        secrets["qiekj_token"] = token
        secrets["qiekj_account_fp_v1"] = QiekjOperationLogic.accountFingerprint(token)
        val store = mockk<TokenStore>()
        every { store.getSecret(any()) } answers {
            val key = firstArg<String>()
            secrets[key]
        }
        every { store.putSecret(any(), any()) } answers {
            val key = firstArg<String>()
            val value = secondArg<String>()
            secrets[key] = value
        }
        return store
    }

    private fun client(handler: (Request) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()

    private fun json(request: Request, body: String, code: Int = 200): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "ERR")
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()

    private fun oldSnapshot(token: String): QiekjCachedSnapshot = QiekjCachedSnapshot(
        account = QiekjAccountInfo(
            userName = "旧名",
            phone = "13800000000",
            campusName = "旧校",
            balanceYuan = "12.34",
            tokenCoin = "5.00",
            integral = "100",
            signedInToday = true,
        ),
        devices = listOf(
            QiekjDevice(
                goodsId = "dev-old",
                goodsName = "旧设备",
                categoryCode = "04",
                workStatus = 0,
                favorite = true,
            ),
        ),
        orders = listOf(
            QiekjOrderItem(
                id = "ord-old",
                orderNo = "ORD-OLD",
                machineName = "旧机",
                payPrice = "1.00",
            ),
        ),
        ownerFingerprint = QiekjOperationLogic.accountFingerprint(token),
    )

    private suspend fun seed(cache: EncryptedCacheStore, snapshot: QiekjCachedSnapshot) {
        cache.put(CACHE_KEY, null, snapshot, QiekjCachedSnapshot.serializer())
    }

    private suspend fun stored(cache: EncryptedCacheStore): QiekjCachedSnapshot? =
        cache.get(CACHE_KEY, QiekjCachedSnapshot.serializer())?.value

    private fun handler(
        info: (Request) -> Response = { json(it, INFO_OK) },
        balance: (Request) -> Response = { json(it, BALANCE_OK) },
        sign: (Request) -> Response = { json(it, SIGN_OK) },
        devices: (Request) -> Response = { json(it, DEVICES_OK) },
        orders: (Request) -> Response = { json(it, ORDERS_OK) },
    ): (Request) -> Response = { request ->
        when (request.url.encodedPath) {
            INFO_PATH -> info(request)
            BALANCE_PATH -> balance(request)
            SIGN_PATH -> sign(request)
            DEVICES_PATH -> devices(request)
            ORDERS_PATH -> orders(request)
            else -> error("unexpected path ${request.url.encodedPath}")
        }
    }

    @Test
    fun successfulRefreshUpdatesAccountListsAndSignState() = runBlocking {
        val token = "token-refresh-success"
        val cache = newCacheStore()
        val old = oldSnapshot(token)
        seed(cache, old)
        val repo = QiekjRepository(client(handler()), mockTokenStore(token), cache)

        val result = repo.refreshDashboard()

        assertEquals(result, stored(cache))
        assertEquals("新名", result.account.userName)
        assertEquals("13900000000", result.account.phone)
        assertEquals("新校", result.account.campusName)
        assertEquals("66.60", result.account.balanceYuan)
        assertEquals("8.80", result.account.tokenCoin)
        assertEquals("200", result.account.integral)
        assertTrue(result.account.signedInToday)
        assertEquals(listOf("dev-new", "dev-old"), result.devices.map { it.goodsId })
        assertTrue("saved old device favorite must survive refresh", result.devices.first { it.goodsId == "dev-old" }.favorite)
        assertEquals(listOf("ord-new"), result.orders.map { it.id })
        assertEquals("2.50", result.orders.single().payPrice)
    }

    @Test
    fun explicitEmptyOrdersClearOldWhileEmptyDevicesKeepSavedAndUnsignedIsAccepted() = runBlocking {
        val token = "token-refresh-empty"
        val cache = newCacheStore()
        val old = oldSnapshot(token)
        seed(cache, old)
        val repo = QiekjRepository(
            client(
                handler(
                    sign = { json(it, """{"code":0,"success":true,"data":{"isSignIn":false}}""") },
                    devices = { json(it, """{"code":0,"success":true,"data":[]}""") },
                    orders = { json(it, """{"code":0,"success":true,"data":{"list":[],"total":0}}""") },
                ),
            ),
            mockTokenStore(token),
            cache,
        )

        val result = repo.refreshDashboard()

        assertFalse("explicit isSignIn=false must be accepted", result.account.signedInToday)
        assertTrue("explicit empty order list must replace old orders", result.orders.isEmpty())
        assertEquals("saved devices remain even when latestUsed is explicitly empty", old.devices, result.devices)
        assertEquals("66.60", result.account.balanceYuan)
        assertEquals(result, stored(cache))
    }

    @Test
    fun signBusinessFailureKeepsOldSignedInTrueWhileOtherFieldsUpdateAndReportsError() = runBlocking {
        val token = "token-refresh-sign-business"
        val cache = newCacheStore()
        val old = oldSnapshot(token)
        seed(cache, old)
        val repo = QiekjRepository(
            client(
                handler(
                    sign = { json(it, """{"code":500,"success":false,"msg":"签到服务繁忙"}""") },
                    devices = { json(it, """{"code":0,"success":true,"data":[]}""") },
                    orders = { json(it, """{"code":0,"success":true,"data":{"list":[]}}""") },
                ),
            ),
            mockTokenStore(token),
            cache,
        )

        val error = runCatching { repo.refreshDashboard() }.exceptionOrNull()

        assertTrue("expected AppError.Business, got $error", error is AppError.Business)
        assertEquals("签到服务繁忙", error?.message)
        val after = stored(cache)!!
        assertTrue("failed sign refresh must not reset cached signedInToday", after.account.signedInToday)
        assertEquals("other successful fields must still commit", "66.60", after.account.balanceYuan)
        assertTrue(after.orders.isEmpty())
        assertEquals(old.devices, after.devices)
    }

    @Test
    fun signNetworkFailureKeepsOldSignedInTrueAndReportsNetworkError() = runBlocking {
        val token = "token-refresh-sign-network"
        val cache = newCacheStore()
        val old = oldSnapshot(token)
        seed(cache, old)
        val repo = QiekjRepository(
            client(handler(sign = { throw IOException("sign offline") })),
            mockTokenStore(token),
            cache,
        )

        val error = runCatching { repo.refreshDashboard() }.exceptionOrNull()

        assertTrue("expected AppError.Network, got $error", error is AppError.Network)
        val after = stored(cache)!!
        assertTrue("network failure must not reset cached signedInToday", after.account.signedInToday)
        assertEquals("66.60", after.account.balanceYuan)
    }

    @Test
    fun signMissingIsSignInIsParseFailureAndKeepsOldSignedInTrue() = runBlocking {
        val token = "token-refresh-sign-parse"
        val cache = newCacheStore()
        val old = oldSnapshot(token)
        seed(cache, old)
        val repo = QiekjRepository(
            client(handler(sign = { json(it, """{"code":0,"success":true,"data":{}}""") })),
            mockTokenStore(token),
            cache,
        )

        val error = runCatching { repo.refreshDashboard() }.exceptionOrNull()

        assertTrue("expected AppError.Parse, got $error", error is AppError.Parse)
        val after = stored(cache)!!
        assertTrue("parse failure must not reset cached signedInToday", after.account.signedInToday)
        assertEquals("66.60", after.account.balanceYuan)
    }

    @Test
    fun ordersBusinessFailureKeepsOldOrdersAndReportsError() = runBlocking {
        val token = "token-refresh-orders-business"
        val cache = newCacheStore()
        val old = oldSnapshot(token)
        seed(cache, old)
        val repo = QiekjRepository(
            client(
                handler(
                    orders = { json(it, """{"code":500,"success":false,"msg":"订单服务繁忙"}""") },
                ),
            ),
            mockTokenStore(token),
            cache,
        )

        val error = runCatching { repo.refreshDashboard() }.exceptionOrNull()

        assertTrue("expected AppError.Business, got $error", error is AppError.Business)
        assertEquals("订单服务繁忙", error?.message)
        val after = stored(cache)!!
        assertEquals("failed orders refresh must keep old orders", old.orders, after.orders)
        assertEquals("66.60", after.account.balanceYuan)
        assertTrue(after.account.signedInToday)
    }

    @Test
    fun ordersMalformedItemIsParseFailureAndKeepsOldOrders() = runBlocking {
        val token = "token-refresh-orders-parse"
        val cache = newCacheStore()
        val old = oldSnapshot(token)
        seed(cache, old)
        val repo = QiekjRepository(
            client(
                handler(
                    orders = { json(it, """{"code":0,"success":true,"data":[{"foo":"bar"}]}""") },
                ),
            ),
            mockTokenStore(token),
            cache,
        )

        val error = runCatching { repo.refreshDashboard() }.exceptionOrNull()

        assertTrue("expected AppError.Parse, got $error", error is AppError.Parse)
        val after = stored(cache)!!
        assertEquals("malformed orders must keep old orders", old.orders, after.orders)
        assertEquals("66.60", after.account.balanceYuan)
    }

    @Test
    fun devicesMalformedPayloadIsParseFailureAndKeepsOldDevices() = runBlocking {
        val token = "token-refresh-devices-parse"
        val cache = newCacheStore()
        val old = oldSnapshot(token)
        seed(cache, old)
        val repo = QiekjRepository(
            client(
                handler(
                    devices = { json(it, """{"code":0,"success":true,"data":{"list":"oops"}}""") },
                ),
            ),
            mockTokenStore(token),
            cache,
        )

        val error = runCatching { repo.refreshDashboard() }.exceptionOrNull()

        assertTrue("expected AppError.Parse, got $error", error is AppError.Parse)
        val after = stored(cache)!!
        assertEquals("malformed device list must keep old devices", old.devices, after.devices)
        assertEquals(listOf("ord-new"), after.orders.map { it.id })
    }

    @Test
    fun reloginFailureOnFirstSubrequestLeavesEntireOldCacheUntouchedAndStopsFurtherCalls() = runBlocking {
        val token = "token-refresh-relogin"
        val cache = newCacheStore()
        val old = oldSnapshot(token)
        seed(cache, old)
        val paths = mutableListOf<String>()
        val repo = QiekjRepository(
            client { request ->
                paths += request.url.encodedPath
                when (request.url.encodedPath) {
                    INFO_PATH -> json(request, """{"code":2,"success":false,"msg":"未登录"}""")
                    else -> error("after re-login rejection no further refresh call should run")
                }
            },
            mockTokenStore(token),
            cache,
        )

        val error = runCatching { repo.refreshDashboard() }.exceptionOrNull()

        assertTrue("expected AppError.ReLoginRequired, got $error", error is AppError.ReLoginRequired)
        assertEquals(listOf(INFO_PATH), paths)
        assertEquals("re-login must not overwrite or clear old cache", old, stored(cache))
    }

    @Test
    fun allRequestsFailLeavesOldCacheUntouchedAndReportsFailure() = runBlocking {
        val token = "token-refresh-all-fail"
        val cache = newCacheStore()
        val old = oldSnapshot(token)
        seed(cache, old)
        val repo = QiekjRepository(
            client { throw IOException("offline") },
            mockTokenStore(token),
            cache,
        )

        val error = runCatching { repo.refreshDashboard() }.exceptionOrNull()

        assertTrue("expected AppError.Network, got $error", error is AppError.Network)
        assertEquals(old, stored(cache))
    }

    @Test
    fun cancellationDuringInFlightRefreshPropagatesAndDoesNotWriteCache() = runBlocking {
        val token = "token-refresh-cancel"
        val cache = newCacheStore()
        val old = oldSnapshot(token)
        seed(cache, old)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val repo = QiekjRepository(
            client { request ->
                when (request.url.encodedPath) {
                    INFO_PATH -> {
                        entered.countDown()
                        assertTrue("test did not release info request", release.await(5, TimeUnit.SECONDS))
                        json(request, INFO_OK)
                    }
                    BALANCE_PATH -> json(request, BALANCE_OK)
                    SIGN_PATH -> json(request, SIGN_OK)
                    DEVICES_PATH -> json(request, DEVICES_OK)
                    ORDERS_PATH -> json(request, ORDERS_OK)
                    else -> error("unexpected path ${request.url.encodedPath}")
                }
            },
            mockTokenStore(token),
            cache,
        )
        val pending = async(Dispatchers.IO) { repo.refreshDashboard() }
        try {
            assertTrue("info request never started", entered.await(5, TimeUnit.SECONDS))
            pending.cancel()
            release.countDown()
            val error = runCatching { withTimeout(5_000) { pending.await() } }.exceptionOrNull()
            assertTrue("expected CancellationException, got $error", error is CancellationException)
        } finally {
            release.countDown()
        }
        assertEquals("cancelled refresh must not write cache", old, stored(cache))
    }
}
