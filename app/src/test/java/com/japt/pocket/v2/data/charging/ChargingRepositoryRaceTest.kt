package com.japt.pocket.v2.data.charging

import com.japt.pocket.v2.domain.charging.ChargingOutlet
import com.japt.pocket.v2.domain.charging.ChargingOutletStatus
import com.japt.pocket.v2.domain.charging.OutletAvailability

import com.japt.pocket.v2.data.auth.InMemorySharedPreferences
import com.japt.pocket.v2.data.auth.TokenStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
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
import org.junit.Test

class ChargingRepositoryRaceTest {
    private val baseUrl: HttpUrl = "https://wemp.issks.com".toHttpUrl()
    private val tokenKey = TokenStore.CHARGING_TOKEN_KEY
    private val mobileKey = "issks_charge_mobile"
    private val recordKey = "issks_charge_last_record"
    private val availableOutlet = ChargingOutletStatus(
        outletNo = "OUTLET-1",
        serialNo = 1,
        name = "01号插座",
        availability = OutletAvailability.AVAILABLE,
        hardwareOnline = true,
        billingType = 1,
        stationBillingTypeId = 212403L,
    )

    private fun storeWithSession(
        token: String = "token-old",
        mobile: String = "13800000000",
        lastRecord: String? = null,
    ): TokenStore = TokenStore(InMemorySharedPreferences()).also { store ->
        store.putSecret(tokenKey, token)
        store.putSecret(mobileKey, mobile)
        store.putSecret(recordKey, lastRecord)
    }

    private fun jsonResponse(request: Request, body: String): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
        .build()

    /** 真实 OkHttp 请求在拦截器内被闸门卡住，模拟旧账号响应已经发出但晚于换号才到达。 */
    private fun gatedClient(
        arrived: CompletableDeferred<Unit>,
        release: CompletableDeferred<Unit>,
        body: String,
    ): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(
            Interceptor { chain ->
                val request = chain.request()
                arrived.complete(Unit)
                runBlocking { withTimeout(5_000L) { release.await() } }
                jsonResponse(request, body)
            },
        )
        .build()

    @Test
    fun lateAccountResponseFromOldTokenCannotOverwriteNewAccountMobile() = runBlocking {
        val store = storeWithSession()
        val arrived = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val repository = ChargingRepository(
            tokenStore = store,
            client = gatedClient(
                arrived,
                release,
                """{"code":"1","data":{"funds":10.15,"userMobile":"13800000000"}}""",
            ),
            baseUrl = baseUrl,
        )

        val oldRefresh = async { repository.refreshAccount() }
        withTimeout(5_000L) { arrived.await() }

        // 旧请求在途时切换到新账号。
        store.putSecret(tokenKey, "token-new")
        store.putSecret(mobileKey, "13900000000")
        release.complete(Unit)

        val staleAccount = oldRefresh.await()
        assertEquals("13800000000", staleAccount.mobile)
        assertEquals("13900000000", repository.savedMobile())
        assertEquals("token-new", store.getSecret(tokenKey))
    }

    @Test
    fun lateAccountResponseCannotResurrectDataAfterLogout() = runBlocking {
        val store = storeWithSession()
        val arrived = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val repository = ChargingRepository(
            tokenStore = store,
            client = gatedClient(
                arrived,
                release,
                """{"code":"1","data":{"funds":10.15,"userMobile":"13800000000"}}""",
            ),
            baseUrl = baseUrl,
        )

        val oldRefresh = async { runCatching { repository.refreshAccount() } }
        withTimeout(5_000L) { arrived.await() }
        repository.clearSession()
        release.complete(Unit)

        // clearSession 会立即取消在途 OkHttp 请求，允许抛出取消/网络异常，但绝不得复活旧会话数据。
        oldRefresh.await()
        assertFalse(repository.hasSession())
        assertNull(repository.savedMobile())
        assertNull(store.getSecret(recordKey))
    }

    @Test
    fun lateStartResponseFromOldTokenCannotOverwriteNewAccountRecord() = runBlocking {
        val store = storeWithSession(lastRecord = "111")
        val arrived = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val repository = ChargingRepository(
            tokenStore = store,
            client = gatedClient(
                arrived,
                release,
                """{"code":"1","success":true,"data":{"recordId":333,"state":true,"message":"启动成功"}}""",
            ),
            baseUrl = baseUrl,
        )

        val oldStart = async {
            repository.startCharging(availableOutlet, sessionEpoch = repository.currentSessionEpoch())
        }
        withTimeout(5_000L) { arrived.await() }
        store.putSecret(tokenKey, "token-new")
        store.putSecret(mobileKey, "13900000000")
        store.putSecret(recordKey, "222")
        release.complete(Unit)

        val staleResult = oldStart.await()
        assertEquals(333L, staleResult.recordId)
        assertEquals("222", store.getSecret(recordKey))
        assertEquals("13900000000", repository.savedMobile())
    }

    @Test
    fun lateStartResponseCannotResurrectRecordAfterLogout() = runBlocking {
        val store = storeWithSession(lastRecord = "111")
        val arrived = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val repository = ChargingRepository(
            tokenStore = store,
            client = gatedClient(
                arrived,
                release,
                """{"code":"1","success":true,"data":{"recordId":333,"state":true,"message":"启动成功"}}""",
            ),
            baseUrl = baseUrl,
        )

        val oldStart = async {
            runCatching { repository.startCharging(availableOutlet, sessionEpoch = repository.currentSessionEpoch()) }
        }
        withTimeout(5_000L) { arrived.await() }
        repository.clearSession()
        release.complete(Unit)

        // clearSession 会立即取消在途 OkHttp 请求，允许抛出取消/网络异常，但绝不得写回旧订单号。
        oldStart.await()
        assertFalse(repository.hasSession())
        assertNull(repository.savedMobile())
        assertNull(store.getSecret(recordKey))
    }

    @Test
    fun lateStopResponseFromOldTokenCannotClearNewAccountRecord() = runBlocking {
        val store = storeWithSession(lastRecord = "111")
        val arrived = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val repository = ChargingRepository(
            tokenStore = store,
            client = gatedClient(arrived, release, """{"code":"1","data":"停止成功"}"""),
            baseUrl = baseUrl,
        )

        val oldStop = async {
            repository.stopCharging(111L, sessionEpoch = repository.currentSessionEpoch())
        }
        withTimeout(5_000L) { arrived.await() }
        store.putSecret(tokenKey, "token-new")
        store.putSecret(mobileKey, "13900000000")
        store.putSecret(recordKey, "222")
        release.complete(Unit)

        val staleResult = oldStop.await()
        assertEquals("停止成功", staleResult.message)
        assertEquals("222", store.getSecret(recordKey))
        assertEquals("13900000000", repository.savedMobile())
    }

    @Test
    fun matchingTokenStillPersistsAccountAndRecordLifecycle() = runBlocking {
        val store = storeWithSession(lastRecord = null)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("token-old", request.header("token"))
            when (request.url.encodedPath) {
                "/user/v1/userInfo" -> jsonResponse(
                    request,
                    """{"code":"1","data":{"funds":12.5,"userMobile":"13800000000"}}""",
                )
                "/charge/v1/charging/open" -> jsonResponse(
                    request,
                    """{"code":"1","success":true,"data":{"recordId":456,"state":true,"message":"启动成功"}}""",
                )
                "/charge/v1/end-charge/with-id" -> jsonResponse(
                    request,
                    """{"code":"1","data":"停止成功"}""",
                )
                else -> error("unexpected path: ${request.url.encodedPath}")
            }
        }.build()
        val repository = ChargingRepository(store, client, baseUrl)

        repository.refreshAccount()
        assertEquals("13800000000", repository.savedMobile())

        repository.startCharging(availableOutlet, sessionEpoch = repository.currentSessionEpoch())
        assertEquals("456", store.getSecret(recordKey))

        repository.stopCharging(456L, sessionEpoch = repository.currentSessionEpoch())
        assertNull(store.getSecret(recordKey))
        assertEquals("13800000000", repository.savedMobile())
    }

    @Test
    fun queuedOldSessionWriteCannotSendWithNewAccountToken() = runBlocking {
        val store = storeWithSession()
        var requests = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            jsonResponse(chain.request(), """{"code":"1","success":true,"data":{"recordId":456,"state":true}}""")
        }.build()
        val repository = ChargingRepository(store, client, baseUrl)
        val oldEpoch = repository.currentSessionEpoch()
        repository.clearSession()
        store.putSecret(tokenKey, "token-new")
        store.putSecret(mobileKey, "13900000000")

        val startError = runCatching {
            repository.startCharging(availableOutlet, sessionEpoch = oldEpoch)
        }.exceptionOrNull()
        val stopError = runCatching {
            repository.stopCharging(456L, sessionEpoch = oldEpoch)
        }.exceptionOrNull()

        assertEquals("闪开账号已切换，请重新确认当前账号的插座状态", startError?.message)
        assertEquals("闪开账号已切换，请重新确认当前账号的插座状态", stopError?.message)
        assertEquals(0, requests)
        assertEquals("token-new", store.getSecret(tokenKey))
        assertEquals(null, store.getSecret(recordKey))
    }

    @Test
    fun outletDetailA0340PropagatesAuthExpiredInsteadOfUnknown() = runBlocking {
        val store = storeWithSession()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            when {
                request.url.encodedPath.contains("/charge/v1/outlet/station/outlets/") -> jsonResponse(
                    request,
                    """{"code":"1","data":[{"outletNo":"O-1","outletSerialNo":1,"vOutletName":"1号口"}]}""",
                )
                request.url.encodedPath.contains("/charge/v1/charging/outlet/") -> jsonResponse(
                    request,
                    """{"code":"A0340","msg":"登录已过期"}""",
                )
                else -> error("unexpected path: ${request.url.encodedPath}")
            }
        }.build()
        val repository = ChargingRepository(store, client, baseUrl)

        val err = runCatching { repository.loadOutletStatuses(1L) }.exceptionOrNull()
        assertEquals(true, (err as? com.japt.pocket.v2.domain.charging.ChargingException)?.authExpired)
    }
}
