package com.japt.pocket.v2.data.bpm

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.crypto.TextCipher
import com.japt.pocket.v2.core.network.AppUserAgent
import com.japt.pocket.v2.core.network.MemoryCookieJar
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.auth.CasClient
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.auth.ZfAuthClient
import com.japt.pocket.v2.data.db.EncryptedCacheDao
import com.japt.pocket.v2.data.db.EncryptedCacheEntity
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * loadLeaveForm 的真实加载链路测试：假 OkHttp 传输 + 真实 AuthSessionController / EncryptedCacheStore。
 * 覆盖正常缓存、同账号续登保留缓存、加载期间换号后旧结果不回写。
 */
class BpmLeaveFormAccountGateTest {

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

    private class Fixture {
        var casHint: String? = "20240000"
        var casTgt: String? = "TGT-OLD"
        var casIssuedAt: Long = 100L
        var zfHint: String? = null
        var zfLoggedIn: Boolean = false
        var zfLoginAt: Long = 0L
        var casPassword: String? = null
        var zfPassword: String? = null

        val tokenStore = mockk<TokenStore>(relaxed = true).also { store ->
            every { store.autoReloginEnabled } returns false
            every { store.casTgt } answers { this@Fixture.casTgt }
            every { store.casTgt = any() } answers { this@Fixture.casTgt = firstArg() }
            every { store.casTgtIssuedAt } answers { this@Fixture.casIssuedAt }
            every { store.casTgtIssuedAt = any() } answers { this@Fixture.casIssuedAt = firstArg() }
            every { store.casAccountHint } answers { this@Fixture.casHint }
            every { store.casAccountHint = any() } answers { this@Fixture.casHint = firstArg() }
            every { store.casSavedPassword } answers { this@Fixture.casPassword }
            every { store.casSavedPassword = any() } answers { this@Fixture.casPassword = firstArg() }
            every { store.zfLoggedIn } answers { this@Fixture.zfLoggedIn }
            every { store.zfLoggedIn = any() } answers { this@Fixture.zfLoggedIn = firstArg() }
            every { store.zfLoginAt } answers { this@Fixture.zfLoginAt }
            every { store.zfLoginAt = any() } answers { this@Fixture.zfLoginAt = firstArg() }
            every { store.zfAccountHint } answers { this@Fixture.zfHint }
            every { store.zfAccountHint = any() } answers { this@Fixture.zfHint = firstArg() }
            every { store.zfSavedPassword } answers { this@Fixture.zfPassword }
            every { store.zfSavedPassword = any() } answers { this@Fixture.zfPassword = firstArg() }
        }
        val casClient = mockk<CasClient>(relaxed = true).also { client ->
            coEvery { client.login(any(), any(), any(), any(), any(), any()) } answers {
                CasClient.LoginResult("TGT-${firstArg<String>()}", null)
            }
        }
        val zfAuthClient = mockk<ZfAuthClient>(relaxed = true)
        val bpmCookieJar = MemoryCookieJar()
        val cacheStore = EncryptedCacheStore(InMemoryCacheDao(), FakeCipher(), Json { ignoreUnknownKeys = true })
        val controller = AuthSessionController(
            tokenStore = tokenStore,
            casClient = casClient,
            zfAuthClient = zfAuthClient,
            cacheStore = cacheStore,
            portalCookieJar = MemoryCookieJar(),
            libCookieJar = MemoryCookieJar(),
            bpmCookieJar = bpmCookieJar,
            zfCookieJar = MemoryCookieJar(),
        )
    }

    private fun jsonResponse(request: Request, body: String, contentType: String = "application/json; charset=utf-8"): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody(contentType.toMediaType()))
            .build()

    private fun newClient(
        fixture: Fixture,
        onFormRequest: () -> Unit = {},
    ): BpmClient {
        val http = OkHttpClient.Builder().addInterceptor(
            Interceptor { chain ->
                val request = chain.request()
                val url = request.url.toString()
                when {
                    url.contains("shiro-cas") -> {
                        // 模拟 CAS 落地后的 Shiro 会话 Cookie（应用拦截器直接返回响应时需手动写入 CookieJar）。
                        val cookie = Cookie.Builder()
                            .name("JSESSIONID")
                            .value("shiro-session-test")
                            .domain("swzx.japt.com.cn")
                            .path("/")
                            .build()
                        fixture.bpmCookieJar.saveFromResponse("https://swzx.japt.com.cn/".toHttpUrl(), listOf(cookie))
                        jsonResponse(request, "ok", "text/html; charset=utf-8")
                    }
                    url.contains("tryLoginUserInfo") -> jsonResponse(
                        request,
                        """{"data":{"tokenId":"token-test","userId":"u-1","orgId":"org-1","userName":"张三"}}""",
                    )
                    url.contains("processes/tasks/form/json") -> {
                        onFormRequest()
                        jsonResponse(request, LEAVE_FORM_JSON)
                    }
                    url.contains("processes/tasks/node/nodeAndUsers") -> jsonResponse(request, """{"data":[]}""")
                    else -> error("unexpected BPM test request: ${request.method} $url")
                }
            },
        ).build()
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
        return BpmClient(
            http = http,
            probeHttp = http,
            auth = fixture.controller,
            cookieJar = fixture.bpmCookieJar,
            uaHolder = AppUserAgent(),
            cacheStore = fixture.cacheStore,
            json = json,
        )
    }

    @Test
    fun normalLoadCachesFormAndSameAccountReloginKeepsCachedForm() = runBlocking {
        val f = Fixture()
        val client = newClient(f)
        f.controller.loginCas("20240001", "pw", null, null, rememberCredentials = false)
        val epochAfterLogin = f.controller.currentCasAccountEpoch()

        val form = client.loadLeaveForm()

        assertTrue(form.hasSchemaFields)
        assertEquals(SchoolConfig.BPM_LEAVE_PROCESS_ID, form.processId)
        val cached = f.cacheStore.get(BpmClient.KEY_LEAVE_FORM, BpmLeaveForm.serializer())
        assertNotNull(cached)
        assertEquals(form.docUnid, cached!!.value.docUnid)
        assertEquals("doc-test", cached.value.docUnid)

        // 同一 CAS 账号重新认证：不推进账号代次、不清 CAS 缓存。
        f.controller.loginCas("20240001", "pw-new", null, null, rememberCredentials = false)
        assertEquals(epochAfterLogin, f.controller.currentCasAccountEpoch())
        val stillCached = f.cacheStore.get(BpmClient.KEY_LEAVE_FORM, BpmLeaveForm.serializer())
        assertNotNull(stillCached)
        assertEquals("doc-test", stillCached!!.value.docUnid)
    }

    @Test
    fun inFlightLoadFromOldCasAccountReturnsFormButDoesNotWriteCacheAfterSwitch() = runBlocking {
        val f = Fixture()
        val formRequested = CountDownLatch(1)
        val releaseForm = CountDownLatch(1)
        var blockForm = true
        val client = newClient(f) {
            if (blockForm) {
                formRequested.countDown()
                assertTrue(releaseForm.await(5, TimeUnit.SECONDS))
            }
        }
        f.controller.loginCas("20240001", "pw", null, null, rememberCredentials = false)
        val oldEpoch = f.controller.currentCasAccountEpoch()

        val inFlight = async(Dispatchers.IO) { client.loadLeaveForm() }
        try {
            assertTrue(formRequested.await(5, TimeUnit.SECONDS))
            // 旧账号表单请求仍在途时切换账号，清理 CAS 归属缓存并推进账号代次。
            f.controller.loginCas("20240002", "pw", null, null, rememberCredentials = false)
            assertEquals(oldEpoch + 1, f.controller.currentCasAccountEpoch())
            blockForm = false
            releaseForm.countDown()

            val form = inFlight.await()
            // 正常返回旧请求的解析结果（未破坏同一次加载的返回值）……
            assertTrue(form.hasSchemaFields)
            assertEquals("doc-test", form.docUnid)
            // ……但旧账号结果绝不能写入（或重新写回）CAS 缓存。
            assertNull(f.cacheStore.get(BpmClient.KEY_LEAVE_FORM, BpmLeaveForm.serializer()))
        } finally {
            blockForm = false
            releaseForm.countDown()
        }
    }

    companion object {
        private const val LEAVE_FORM_JSON =
            """{"meta":{"success":true,"statusCode":200,"message":"ok"},"data":{"docUnid":"doc-test","WF_FormNumber":"F_STU_LEAVE_01","WF_ProcessName":"学生请假审批表","WF_CurrentNodeName":"学生填报","buttonList":[{"id":"act_submit","name":"提交"}],"xm":"张三","FORMDESIGNERCONFIG":[{"name":"Input","props":{"name":"qjyy","componentTitle":"请假事由","required":true}}]}}"""
    }
}
