package com.japt.pocket.v2.feature.qiekj

import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.crypto.TextCipher
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.db.EncryptedCacheDao
import com.japt.pocket.v2.data.db.EncryptedCacheEntity
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.core.usage.ActiveRunObservation
import com.japt.pocket.v2.data.qiekj.QiekjActiveRun
import com.japt.pocket.v2.data.qiekj.QiekjDevice
import com.japt.pocket.v2.data.qiekj.QiekjOperationLogic
import com.japt.pocket.v2.data.qiekj.QiekjRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class QiekjLifeViewModelAutoReconcileTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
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

    private fun mockTokenStore(token: String): TokenStore {
        val secrets = ConcurrentHashMap<String, String>()
        secrets["qiekj_token"] = token
        secrets["qiekj_account_fp_v1"] = QiekjOperationLogic.accountFingerprint(token)
        val store = mockk<TokenStore>()
        every { store.getSecret(any()) } answers {
            secrets[firstArg<String>()]
        }
        every { store.putSecret(any(), any()) } answers {
            secrets[firstArg<String>()] = secondArg()
        }
        return store
    }

    private fun jsonResponse(request: Request, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()

    @Test
    fun twoStoppedProbesAutomaticallyReconcileBillWithoutAnotherTapOrStopRequest() = runTest(dispatcher) {
        val token = "token-auto-monitor"
        val cache = EncryptedCacheStore(InMemoryCacheDao(), FakeCipher(), Json { ignoreUnknownKeys = true })
        val run = QiekjActiveRun(
            device = QiekjDevice(
                goodsId = "water-auto-1",
                goodsName = "自动对账测试饮水机",
                categoryCode = "04",
                imei = "imei-test",
            ),
            skuId = "sku-auto",
            orderNo = "run-auto-old",
            startedAtMillis = 100L,
            ownerFingerprint = QiekjOperationLogic.accountFingerprint(token),
        )
        cache.put("qiekj_active_run_v1", null, run, QiekjActiveRun.serializer(), 100L)
        val paths = Collections.synchronizedList(mutableListOf<String>())
        val syncCalls = AtomicInteger(0)
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            paths += path
            when (path) {
                "/goods/water/sync" -> {
                    syncCalls.incrementAndGet()
                    jsonResponse(
                        request,
                        """{"code":0,"success":true,"data":{"workStatus":1,"status":6,"identify":"order-auto-monitor"}}""",
                    )
                }
                "/order/afterPay/creating" -> jsonResponse(
                    request,
                    """{"code":0,"success":true,"data":{"orderId":"bill-auto-monitor","payPrice":"0.06"}}""",
                )
                "/order/detail" -> jsonResponse(
                    request,
                    """{"code":0,"success":true,"data":{"orderNo":"order-auto-monitor","orderStatus":1,"payPrice":"0.06"}}""",
                )
                "/user/info", "/user/balance", "/signin/todaySignIn", "/goods/latestUsed", "/order/list" ->
                    jsonResponse(request, """{"code":0,"success":true,"data":{}}""")
                else -> error("automatic stop settlement must not send another remote stop or direct payment: $path")
            }
        }).build()
        val repo = QiekjRepository(http, mockTokenStore(token), cache)
        val viewModel = QiekjLifeViewModel(repo)
        var collector: kotlinx.coroutines.Job? = null
        try {
            collector = backgroundScope.launch { viewModel.state.collect {} }
            testScheduler.runCurrent()
            viewModel.setForeground(true)

            fun await(message: String, condition: () -> Boolean) {
                val deadline = System.nanoTime() + 8_000_000_000L
                while (!condition() && System.nanoTime() < deadline) {
                    testScheduler.runCurrent()
                    Thread.sleep(20)
                }
                if (!condition()) {
                    throw AssertionError("$message; sync=$syncCalls paths=${paths.toList()} state=${viewModel.state.value}")
                }
            }

            await("first read-only probe should see STOPPED") {
                syncCalls.get() == 1 && viewModel.state.value.autoDetection.lastObservation == ActiveRunObservation.STOPPED
            }
            assertEquals("one STOPPED probe is not confirmation", false, viewModel.state.value.autoDetection.confirmedStopped)
            testScheduler.advanceTimeBy(4_050L)
            await("bill should be settled automatically after second STOPPED probe") {
                paths.contains("/order/detail") && viewModel.state.value.activeRun == null
            }
            testScheduler.runCurrent()

            assertEquals("two probes plus one fresh pre-settlement read", 3, syncCalls.get())
            assertEquals(1, paths.count { it == "/order/afterPay/creating" })
            assertTrue(paths.none { it == "/goods/endWater" || it == "/pay/unify/prePay" || it == "/pay/unify/pay" })
            assertNull(viewModel.state.value.activeRun)
            assertTrue(viewModel.state.value.message.orEmpty().contains("已结束出水并结算"))
        } finally {
            // ViewModel owns an infinite foreground probe loop; cancel it before runTest drains the scheduler.
            viewModel.setForeground(false)
            viewModel.viewModelScope.cancel()
            collector?.cancel()
            testScheduler.runCurrent()
        }
    }
}
