package com.japt.pocket.v2.data.qiekj

import com.japt.pocket.v2.core.crypto.TextCipher
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.db.EncryptedCacheDao
import com.japt.pocket.v2.data.db.EncryptedCacheEntity
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class QiekjRepositorySafetyTest {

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

    private fun jsonResponse(request: Request, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()

    private fun device(goodsId: String, name: String, categoryCode: String, imei: String = "") = QiekjDevice(
        goodsId = goodsId,
        goodsName = name,
        categoryCode = categoryCode,
        imei = imei,
    )

    @Test
    fun concurrentAfterpayStartsOnlyUnlockOnceAndKeepFirstActiveRun() = runBlocking {
        val token = "token-concurrency"
        val cache = newCacheStore()
        val unlockEntered = CountDownLatch(1)
        val releaseUnlock = CountDownLatch(1)
        val unlockCalls = AtomicInteger(0)
        val http = client { request ->
            when (request.url.encodedPath) {
                "/goods/shower/unlock" -> {
                    val call = unlockCalls.incrementAndGet()
                    if (call == 1) {
                        unlockEntered.countDown()
                        assertTrue("test did not release unlock", releaseUnlock.await(3, TimeUnit.SECONDS))
                    }
                    jsonResponse(request, """{"code":0,"success":true,"data":{"orderNo":"order-$call"}}""")
                }
                else -> error("unexpected path ${request.url.encodedPath}")
            }
        }
        val repository = QiekjRepository(http, mockTokenStore(token), cache)
        val firstDevice = device("shower-a", "淋浴 A", "08")
        val secondDevice = device("shower-b", "淋浴 B", "08")
        val sku = QiekjSkuOption(skuId = "sku-1", name = "单次", priceYuan = "1.00")

        val first = async(Dispatchers.IO) { repository.startWaterOrShower(firstDevice, sku) }
        try {
            assertTrue("first unlock never started", unlockEntered.await(2, TimeUnit.SECONDS))
            val second = async(Dispatchers.IO) {
                runCatching { repository.startWaterOrShower(secondDevice, sku) }
            }
            val secondBeforeRelease = withTimeoutOrNull(500L) { second.await() }
            assertNull("second start must wait behind the account mutex", secondBeforeRelease)
            assertEquals("only the first unlock may reach the server", 1, unlockCalls.get())

            releaseUnlock.countDown()
            val firstRun = first.await()
            val secondOutcome = second.await()

            assertEquals("order-1", firstRun.orderNo)
            assertEquals("shower-a", firstRun.device.goodsId)
            val error = secondOutcome.exceptionOrNull()
            assertTrue("second start must be rejected as Business, was $error", error is AppError.Business)
            assertEquals(QiekjOperationLogic.ACTIVE_AFTERPAY_BLOCK_MESSAGE, error?.message)
            assertEquals(1, unlockCalls.get())

            val stored = cache.get("qiekj_active_run_v1", QiekjActiveRun.serializer())?.value
            assertEquals("shower-a", stored?.device?.goodsId)
            assertEquals("order-1", stored?.orderNo)
            assertEquals(sku.skuId, stored?.skuId)
        } finally {
            releaseUnlock.countDown()
        }
    }

    @Test
    fun existingActiveRunRejectsBeforeAnyRiskCheckOrUnlock() = runBlocking {
        val token = "token-existing-active"
        val cache = newCacheStore()
        val running = device("running-device", "运行中的淋浴", "08")
        val existing = QiekjActiveRun(
            device = running,
            skuId = "sku-running",
            orderNo = "order-running",
            startedAtMillis = 100L,
            ownerFingerprint = QiekjOperationLogic.accountFingerprint(token),
        )
        cache.put("qiekj_active_run_v1", null, existing, QiekjActiveRun.serializer(), 100L)

        val httpCalls = AtomicInteger(0)
        val http = client { request ->
            httpCalls.incrementAndGet()
            error("no network call is allowed while another afterpay run is active: ${request.url.encodedPath}")
        }
        val repository = QiekjRepository(http, mockTokenStore(token), cache)
        val water = device("water-b", "另一台饮水机", "04")
        val outcome = runCatching {
            repository.startWaterOrShower(
                water,
                QiekjSkuOption(skuId = "sku-water", name = "单次", priceYuan = "1.00"),
            )
        }

        val error = outcome.exceptionOrNull()
        assertTrue("expected Business rejection, was $error", error is AppError.Business)
        assertEquals(QiekjOperationLogic.ACTIVE_AFTERPAY_BLOCK_MESSAGE, error?.message)
        assertEquals("reject before risk preflight and unlock", 0, httpCalls.get())
        val stored = cache.get("qiekj_active_run_v1", QiekjActiveRun.serializer())?.value
        assertEquals("running-device", stored?.device?.goodsId)
        assertEquals("order-running", stored?.orderNo)
    }

    @Test
    fun firstStatusQueryTransportFailureStillAllowsSingleDeferredStartAfterPaidConfirmation() = runBlocking {
        val statusQueries = AtomicInteger(0)
        val startCalls = AtomicInteger(0)
        val paths = Collections.synchronizedList(mutableListOf<String>())
        val http = client { request ->
            val path = request.url.encodedPath
            paths += path
            when (path) {
                "/machine/device_is_start" -> {
                    val call = statusQueries.incrementAndGet()
                    if (call == 1) throw IOException("first device status query lost")
                    jsonResponse(request, """{"code":0,"success":true,"data":{"isStart":false}}""")
                }
                "/trade/order/start" -> {
                    startCalls.incrementAndGet()
                    jsonResponse(request, """{"code":0,"success":true,"msg":"accepted"}""")
                }
                else -> error("unexpected path $path")
            }
        }
        val repository = QiekjRepository(http, mockTokenStore("token-prepay"), newCacheStore())

        val outcome = withTimeout(8_000L) { repository.retryPrepayStart("order-prepay-1") }

        assertEquals("the first transport failure is a poll miss, not an accepted start", 4, statusQueries.get())
        assertEquals("deferred start is sent exactly once", 1, startCalls.get())
        assertFalse(outcome.paidAndStarted)
        assertEquals(QiekjPaymentStatus.CONFIRMED, outcome.paymentStatus)
        assertTrue(outcome.message.contains("启动指令已受理"))
        assertEquals(1, paths.count { it == "/trade/order/start" })
        assertEquals(0, paths.count { it == "/pay/unify/prePay" || it == "/pay/unify/pay" })
    }

    @Test
    fun acceptedStartIsNeverRepliedOnLaterExplicitFalseStatuses() = runBlocking {
        val statusQueries = AtomicInteger(0)
        val startCalls = AtomicInteger(0)
        val http = client { request ->
            when (request.url.encodedPath) {
                "/machine/device_is_start" -> {
                    statusQueries.incrementAndGet()
                    jsonResponse(request, """{"code":0,"success":true,"data":{"isStart":false}}""")
                }
                "/trade/order/start" -> {
                    startCalls.incrementAndGet()
                    jsonResponse(request, """{"code":0,"success":true,"msg":"accepted"}""")
                }
                else -> error("unexpected path ${request.url.encodedPath}")
            }
        }
        val repository = QiekjRepository(http, mockTokenStore("token-prepay"), newCacheStore())

        val outcome = withTimeout(8_000L) { repository.retryPrepayStart("order-prepay-2") }

        assertEquals(4, statusQueries.get())
        assertEquals("startAccepted must remain the single-send guard", 1, startCalls.get())
        assertFalse(outcome.paidAndStarted)
        assertEquals(QiekjPaymentStatus.CONFIRMED, outcome.paymentStatus)
        assertTrue(outcome.message.contains("启动指令已受理"))
    }

    private fun activeWaterRun(token: String) = QiekjActiveRun(
        device = device("water-10-603", "10-603饮水机", "04", imei = "imei-test"),
        skuId = "sku-hot-water",
        orderNo = "run-order-old",
        startedAtMillis = 100L,
        ownerFingerprint = QiekjOperationLogic.accountFingerprint(token),
    )

    @Test
    fun alreadyStoppedWaterReconcilesBillWithoutSendingRemoteStop() = runBlocking {
        val token = "token-stopped-water"
        val cache = newCacheStore()
        val run = activeWaterRun(token)
        cache.put("qiekj_active_run_v1", null, run, QiekjActiveRun.serializer(), 100L)
        val paths = Collections.synchronizedList(mutableListOf<String>())
        val http = client { request ->
            val path = request.url.encodedPath
            paths += path
            when (path) {
                "/goods/water/sync" -> jsonResponse(
                    request,
                    """{"code":0,"success":true,"data":{"workStatus":1,"status":6,"identify":"order-stopped-1"}}""",
                )
                "/order/afterPay/creating" -> jsonResponse(
                    request,
                    """{"code":0,"success":true,"data":{"orderId":"bill-1","payPrice":"0.05"}}""",
                )
                "/order/detail" -> jsonResponse(
                    request,
                    """{"code":0,"success":true,"data":{"orderNo":"order-stopped-1","orderStatus":1,"payPrice":"0.05"}}""",
                )
                else -> error("unexpected write/payment path $path")
            }
        }
        val repository = QiekjRepository(http, mockTokenStore(token), cache)

        val result = withTimeout(5_000L) { repository.stopWaterOrShower(run) }

        assertEquals(QiekjStopStatus.SETTLED, result.status)
        assertEquals("order-stopped-1", result.orderNo)
        assertTrue(result.autoPaid)
        assertEquals(0, paths.count { it == "/goods/endWater" })
        assertEquals(1, paths.count { it == "/order/afterPay/creating" })
        assertTrue(paths.none { it == "/pay/unify/prePay" || it == "/pay/unify/pay" })
        assertNull(cache.get("qiekj_active_run_v1", QiekjActiveRun.serializer()))
    }

    @Test
    fun explicitRemoteStopRejectionWhileRunningKeepsActiveRunForDeviceSideEnd() = runBlocking {
        val token = "token-running-water"
        val cache = newCacheStore()
        val run = activeWaterRun(token)
        cache.put("qiekj_active_run_v1", null, run, QiekjActiveRun.serializer(), 100L)
        val endCalls = AtomicInteger(0)
        val syncCalls = AtomicInteger(0)
        val http = client { request ->
            when (request.url.encodedPath) {
                "/goods/water/sync" -> {
                    syncCalls.incrementAndGet()
                    jsonResponse(request, """{"code":0,"success":true,"data":{"workStatus":2,"status":4,"identify":""}}""")
                }
                "/goods/endWater" -> {
                    endCalls.incrementAndGet()
                    jsonResponse(request, """{"code":4072,"success":false,"msg":"结束失败，请在设备端操作结束","data":null}""")
                }
                else -> error("unexpected path ${request.url.encodedPath}")
            }
        }
        val repository = QiekjRepository(http, mockTokenStore(token), cache)

        val error = withTimeout(6_000L) {
            runCatching { repository.stopWaterOrShower(run) }.exceptionOrNull()
        }

        assertTrue("explicit rejection must stay a Business error, was $error", error is AppError.Business)
        assertTrue(error?.message.orEmpty().contains("请在设备端操作结束"))
        assertTrue(error?.message.orEmpty().contains("设备停止后返回本页核对账单"))
        assertEquals("only one stop request per explicit user action", 1, endCalls.get())
        assertTrue("precheck plus bounded post-rejection sync", syncCalls.get() >= 2)
        val stored = cache.get("qiekj_active_run_v1", QiekjActiveRun.serializer())?.value
        assertEquals(run.startedAtMillis, stored?.startedAtMillis)
        assertFalse("explicit rejection must not lock out reconciliation forever", stored?.stopPendingConfirmation == true)
    }

    @Test
    fun raceAfterPrecheckReconcilesWhenSyncConfirmsStoppedFollowingRejection() = runBlocking {
        val token = "token-race-water"
        val cache = newCacheStore()
        val run = activeWaterRun(token)
        cache.put("qiekj_active_run_v1", null, run, QiekjActiveRun.serializer(), 100L)
        val endCalls = AtomicInteger(0)
        val syncCalls = AtomicInteger(0)
        val paths = Collections.synchronizedList(mutableListOf<String>())
        val http = client { request ->
            val path = request.url.encodedPath
            paths += path
            when (path) {
                "/goods/water/sync" -> {
                    val call = syncCalls.incrementAndGet()
                    val body = if (call == 1) {
                        """{"code":0,"success":true,"data":{"workStatus":2,"status":4,"identify":""}}"""
                    } else {
                        """{"code":0,"success":true,"data":{"workStatus":1,"status":6,"identify":"order-race-1"}}"""
                    }
                    jsonResponse(request, body)
                }
                "/goods/endWater" -> {
                    endCalls.incrementAndGet()
                    jsonResponse(request, """{"code":4072,"success":false,"msg":"结束失败，请在设备端操作结束"}""")
                }
                "/order/afterPay/creating" -> jsonResponse(
                    request,
                    """{"code":0,"success":true,"data":{"orderId":"bill-race-1","payPrice":"0.05"}}""",
                )
                "/order/detail" -> jsonResponse(
                    request,
                    """{"code":0,"success":true,"data":{"orderNo":"order-race-1","orderStatus":1,"payPrice":"0.05"}}""",
                )
                else -> error("unexpected path $path")
            }
        }
        val repository = QiekjRepository(http, mockTokenStore(token), cache)

        val result = withTimeout(5_000L) { repository.stopWaterOrShower(run) }

        assertEquals(QiekjStopStatus.SETTLED, result.status)
        assertEquals("order-race-1", result.orderNo)
        assertEquals(1, endCalls.get())
        assertEquals(2, paths.count { it == "/goods/water/sync" })
        assertTrue(paths.none { it == "/pay/unify/prePay" || it == "/pay/unify/pay" })
        assertNull(cache.get("qiekj_active_run_v1", QiekjActiveRun.serializer()))
    }

    @Test
    fun automaticReconciliationSettlesOnlyAfterFreshStoppedEvidenceWithoutStopRequest() = runBlocking {
        val token = "token-auto-stopped"
        val cache = newCacheStore()
        val run = activeWaterRun(token)
        cache.put("qiekj_active_run_v1", null, run, QiekjActiveRun.serializer(), 100L)
        val paths = Collections.synchronizedList(mutableListOf<String>())
        val http = client { request ->
            val path = request.url.encodedPath
            paths += path
            when (path) {
                "/goods/water/sync" -> jsonResponse(
                    request,
                    """{"code":0,"success":true,"data":{"workStatus":1,"status":6,"identify":"order-auto-1"}}""",
                )
                "/order/afterPay/creating" -> jsonResponse(
                    request,
                    """{"code":0,"success":true,"data":{"orderId":"bill-auto-1","payPrice":"0.08"}}""",
                )
                "/order/detail" -> jsonResponse(
                    request,
                    """{"code":0,"success":true,"data":{"orderNo":"order-auto-1","orderStatus":1,"payPrice":"0.08"}}""",
                )
                else -> error("automatic reconciliation must not send a stop request: $path")
            }
        }
        val repository = QiekjRepository(http, mockTokenStore(token), cache)
        val progress = mutableListOf<String>()

        val result = withTimeout(5_000L) {
            repository.reconcileStoppedWaterOrShower(run) { progress += it }
        }

        assertEquals(QiekjStopStatus.SETTLED, result?.status)
        assertEquals("order-auto-1", result?.orderNo)
        assertEquals(1, paths.count { it == "/goods/water/sync" })
        assertEquals(1, paths.count { it == "/order/afterPay/creating" })
        assertTrue(paths.none { it == "/goods/endWater" || it == "/pay/unify/prePay" || it == "/pay/unify/pay" })
        assertTrue(progress.isNotEmpty())
        assertNull(cache.get("qiekj_active_run_v1", QiekjActiveRun.serializer()))
    }

    @Test
    fun automaticReconciliationDoesNothingWhenFreshProbeStillRunning() = runBlocking {
        val token = "token-auto-running"
        val cache = newCacheStore()
        val run = activeWaterRun(token)
        cache.put("qiekj_active_run_v1", null, run, QiekjActiveRun.serializer(), 100L)
        val paths = Collections.synchronizedList(mutableListOf<String>())
        val http = client { request ->
            val path = request.url.encodedPath
            paths += path
            when (path) {
                "/goods/water/sync" -> jsonResponse(
                    request,
                    """{"code":0,"success":true,"data":{"workStatus":2,"status":4,"identify":""}}""",
                )
                else -> error("running device must not be reconciled, stopped or billed: $path")
            }
        }
        val repository = QiekjRepository(http, mockTokenStore(token), cache)

        val result = withTimeout(5_000L) { repository.reconcileStoppedWaterOrShower(run) }

        assertNull(result)
        assertEquals(listOf("/goods/water/sync"), paths.toList())
        assertTrue(cache.get("qiekj_active_run_v1", QiekjActiveRun.serializer()) != null)
    }

    @Test
    fun automaticReconciliationNeverRunsForPendingConfirmationOrOtherDeviceCategories() = runBlocking {
        val token = "token-auto-guards"
        val cache = newCacheStore()
        val http = client { error("guarded auto reconciliation must stay offline: ${it.url.encodedPath}") }
        val repository = QiekjRepository(http, mockTokenStore(token), cache)
        val pending = activeWaterRun(token).copy(stopPendingConfirmation = true)
        val washer = activeWaterRun(token).copy(device = device("washer", "洗衣机", "06"))

        assertNull(repository.reconcileStoppedWaterOrShower(pending))
        assertNull(repository.reconcileStoppedWaterOrShower(washer))
    }

    @Test
    fun reconcilePendingStopUnlocksWhenRunningAndClearsWhenPaid() = runBlocking {
        val token = "token-reconcile-pending"
        val cache = newCacheStore()
        val heldRun = activeWaterRun(token).copy(
            orderNo = "order-held-1",
            orderId = "id-held-1",
            stopPendingConfirmation = true,
            pendingStopStatus = QiekjStopStatus.STOP_UNCERTAIN.name,
        )
        cache.put("qiekj_active_run_v1", null, heldRun, QiekjActiveRun.serializer(), 100L)

        // 1) 若只读同步发现仍在出水，应解锁 stopPendingConfirmation=false，不死锁。
        val runningHttp = client { request ->
            when (request.url.encodedPath) {
                "/goods/water/sync" -> jsonResponse(
                    request,
                    """{"code":0,"success":true,"data":{"workStatus":2,"status":4}}""",
                )
                else -> error("unexpected path ${request.url.encodedPath}")
            }
        }
        val runningRepo = QiekjRepository(runningHttp, mockTokenStore(token), cache)
        val runningRes = runningRepo.reconcilePendingStop(heldRun)
        assertTrue(runningRes.message.contains("已解锁"))
        val unlocked = cache.get("qiekj_active_run_v1", QiekjActiveRun.serializer())?.value
        assertEquals(false, unlocked?.stopPendingConfirmation)

        // 2) 若已停止且服务端订单已支付，应自动清除活跃卡片。
        cache.put("qiekj_active_run_v1", null, heldRun, QiekjActiveRun.serializer(), 100L)
        val paidHttp = client { request ->
            when (request.url.encodedPath) {
                "/goods/water/sync" -> jsonResponse(
                    request,
                    """{"code":0,"success":true,"data":{"workStatus":1,"status":6,"identify":"order-held-1"}}""",
                )
                "/order/list" -> jsonResponse(
                    request,
                    """{"code":0,"success":true,"data":[{"id":"id-held-1","orderNo":"order-held-1","machineName":"饮水机","payPrice":"0.12","orderStatus":1}]}""",
                )
                "/order/detail" -> jsonResponse(
                    request,
                    """{"code":0,"success":true,"data":{"orderNo":"order-held-1","orderStatus":1,"payPrice":"0.12"}}""",
                )
                else -> error("unexpected path ${request.url.encodedPath}")
            }
        }
        val paidRepo = QiekjRepository(paidHttp, mockTokenStore(token), cache)
        val paidRes = paidRepo.reconcilePendingStop(heldRun)
        assertEquals(QiekjStopStatus.SETTLED, paidRes.status)
        assertNull(cache.get("qiekj_active_run_v1", QiekjActiveRun.serializer()))
    }

    @Test
    fun prepayWalPersistsUncertainOutcomeAndBlocksDuplicateRetryPayment() = runBlocking {
        val token = "token-prepay-wal"
        val cache = newCacheStore()
        val payCalls = AtomicInteger(0)
        val http = client { request ->
            when (request.url.encodedPath) {
                "/trade/create" -> jsonResponse(
                    request,
                    """{"code":0,"success":true,"data":{"tradeNo":"PRE-WAL-1","orderId":"OID-1"}}""",
                )
                "/pay/unify/prePay" -> {
                    payCalls.incrementAndGet()
                    throw IOException("timeout after prePay sent")
                }
                else -> error("unexpected path ${request.url.encodedPath}")
            }
        }
        val repo = QiekjRepository(http, mockTokenStore(token), cache)
        val washer = device("wash-1", "1号洗衣机", "00")
        val sku = QiekjSkuOption(skuId = "sku-wash", name = "标准洗", priceYuan = "3.00")

        val outcome = repo.startPrepayDevice(washer, sku)
        assertEquals("PRE-WAL-1", outcome.orderNo)
        assertEquals(QiekjPaymentStatus.UNCERTAIN, outcome.paymentStatus)
        assertFalse(outcome.canRetryPaymentManually)

        val wal = cache.get("qiekj_pending_prepay_v1", QiekjPendingPrepay.serializer())?.value
        assertEquals("PRE-WAL-1", wal?.orderNo)
        assertEquals(QiekjPaymentStatus.UNCERTAIN, wal?.paymentStatus)

        // 不允许对 UNCERTAIN WAL 再次调用支付
        val retryOutcome = repo.retryPendingPayment("PRE-WAL-1")
        assertEquals(QiekjPaymentStatus.UNCERTAIN, retryOutcome.paymentStatus)
        assertEquals("retryPendingPayment must not re-pay UNCERTAIN order", 1, payCalls.get())

        // 不允许对同一设备重复创建第二笔预付费订单
        val dupError = runCatching { repo.startPrepayDevice(washer, sku) }.exceptionOrNull()
        assertTrue("duplicate prepay must be blocked, got $dupError", dupError is AppError.Business)
    }

    @Test
    fun samePhoneReloginPreservesActiveRunAndMigratesFingerprint() = runBlocking {
        val oldToken = "token-old-expired"
        val newToken = "token-new-fresh"
        val cache = newCacheStore()
        val secrets = ConcurrentHashMap<String, String>()
        secrets["qiekj_token"] = oldToken
        secrets["qiekj_account_fp_v1"] = QiekjOperationLogic.accountFingerprint(oldToken)
        secrets["qiekj_account_phone_v1"] = "13800138000"
        val store = mockk<TokenStore>()
        every { store.getSecret(any()) } answers { secrets[firstArg<String>()] }
        every { store.putSecret(any(), any()) } answers {
            val k = firstArg<String>()
            val v = secondArg<String?>()
            if (v == null) secrets.remove(k) else secrets[k] = v
        }
        val run = activeWaterRun(oldToken).copy(accountPhone = "13800138000")
        cache.put("qiekj_active_run_v1", null, run, QiekjActiveRun.serializer(), 100L)

        val repo = QiekjRepository(client { error("offline") }, store, cache)
        repo.saveToken(newToken, phoneHint = "13800138000")

        val migrated = cache.get("qiekj_active_run_v1", QiekjActiveRun.serializer())?.value
        assertEquals("order should survive same-phone re-login", run.orderNo, migrated?.orderNo)
        assertEquals(QiekjOperationLogic.accountFingerprint(newToken), migrated?.ownerFingerprint)
    }
}
