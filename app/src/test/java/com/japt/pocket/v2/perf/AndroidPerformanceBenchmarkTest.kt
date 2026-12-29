package com.japt.pocket.v2.perf

import android.content.Context
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.japt.pocket.v2.core.crypto.TextCipher
import com.japt.pocket.v2.core.qr.QrDecoder
import com.japt.pocket.v2.data.auth.AuthAccountInfo
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.db.EncryptedCacheDao
import com.japt.pocket.v2.data.db.EncryptedCacheEntity
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.db.ScheduleDao
import com.japt.pocket.v2.data.qiekj.QiekjOperationLogic
import com.japt.pocket.v2.data.qiekj.QiekjRepository
import com.japt.pocket.v2.data.qzxy.QzxyRepository
import com.japt.pocket.v2.data.qzxy.QzxySession
import com.japt.pocket.v2.data.schedule.ScheduleRepository
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardRepository
import com.japt.pocket.v2.data.zf.ZfCalendarInfo
import com.japt.pocket.v2.data.zf.ZfClient
import com.japt.pocket.v2.data.zf.ZfStudentProfile
import com.japt.pocket.v2.data.zf.ZfSyncCoordinator
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.GridLayout
import com.japt.pocket.v2.domain.schedule.NextCourseResolver
import com.japt.pocket.v2.domain.schedule.ScheduleDefaults
import com.japt.pocket.v2.domain.schedule.Semester
import com.japt.pocket.v2.domain.schedule.SessionExpander
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureNanoTime

/**
 * 安卓端真实业务路径性能基线与回归压测（固定 50ms 模拟单次 RTT，消除外部网络抖动）：
 * - 趣智热水钱包/使用码/双月账单刷新（5 路请求）
 * - 胖乖生活仪表盘刷新（5 路请求）
 * - 完美校园校园卡余额与双月流水刷新（4 路请求）
 * - 正方教务学业刷新（6 路请求）
 * - 课表核心引擎热循环（SessionExpander + NextCourseResolver + GridLayout）
 * - 二维码相机帧实时解码（640×480 Y 平面真实 QR 解码）
 */
class AndroidPerformanceBenchmarkTest {

    private companion object {
        const val SIMULATED_RTT_MS = 50L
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

    private fun jsonResponse(request: Request, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()

    @Test
    fun measureAllAndroidCoreBenchmarks() = runBlocking(Dispatchers.IO) {
        val json = Json { encodeDefaults = true; ignoreUnknownKeys = true; isLenient = true }

        // 1. Qzxy refreshWalletAndBills (5 HTTP calls @ 50ms RTT)
        val qzxyCalls = AtomicInteger(0)
        val qzxySession = QzxySession(
            loginCode = "bench-login",
            userId = "bench-user",
            accountId = "bench-acc",
            projectId = "bench-proj",
            telephone = "13800000000",
            displayName = "Bench",
        )
        val qzxyTokenStore = mockk<TokenStore>(relaxed = true).also {
            every { it.getSecret("qzxy_session_json") } returns json.encodeToString(qzxySession)
        }
        val qzxyContext = mockk<Context>(relaxed = true).also {
            every { it.getSystemService(any<String>()) } returns null
        }
        val qzxyHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                qzxyCalls.incrementAndGet()
                Thread.sleep(SIMULATED_RTT_MS)
                val req = chain.request()
                when (req.url.encodedPath) {
                    "/account/wallet" -> jsonResponse(req, """{"success":true,"data":{"money":66.6}}""")
                    "/settlement/campus/userInfo" -> jsonResponse(req, """{"success":true,"data":{"signStatus":1,"amount":25.5}}""")
                    "/account/useCode/new" -> jsonResponse(req, """{"success":true,"data":{"useCode":"CODE1","useCodeStatus":1,"useCodeStartTime":"2026-12-01","resetAvailability":1,"resetAvailabilityWarMark":""}}""")
                    "/order/query/account/bill/list" -> jsonResponse(req, """{"success":true,"data":[{"consumeBillDTO":{"orderId":"o1","consumeDate":"2026-12-20 09:00:00","consumeMoney":"2.50","description":"热水"}}]}""")
                    else -> error("unexpected ${req.url.encodedPath}")
                }
            })
            .build()
        val qzxyRepo = QzxyRepository(
            context = qzxyContext,
            http = qzxyHttp,
            tokenStore = qzxyTokenStore,
            cacheStore = EncryptedCacheStore(InMemoryCacheDao(), FakeCipher(), json),
        )
        val qzxyMs = measureNanoTime {
            val snap = qzxyRepo.refreshWalletAndBills()
            assertEquals(66.6, snap.walletYuan!!, 0.0)
        } / 1_000_000.0

        // 2. Qiekj refreshDashboard (5 HTTP calls @ 50ms RTT)
        val qiekjCalls = AtomicInteger(0)
        val qiekjToken = "bench-qiekj-token"
        val qiekjSecrets = ConcurrentHashMap<String, String>().apply {
            put("qiekj_token", qiekjToken)
            put("qiekj_account_fp_v1", QiekjOperationLogic.accountFingerprint(qiekjToken))
        }
        val qiekjTokenStore = mockk<TokenStore>(relaxed = true).also {
            every { it.getSecret(any()) } answers { qiekjSecrets[firstArg()] }
            every { it.putSecret(any(), any()) } answers {
                val k = firstArg<String>()
                val v = secondArg<String?>()
                if (v == null) qiekjSecrets.remove(k) else qiekjSecrets[k] = v
            }
        }
        val qiekjHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                qiekjCalls.incrementAndGet()
                Thread.sleep(SIMULATED_RTT_MS)
                val req = chain.request()
                when (req.url.encodedPath) {
                    "/user/info" -> jsonResponse(req, """{"code":0,"success":true,"data":{"userName":"Bench","phone":"13900000000","campusName":"吉职"}}""")
                    "/user/balance" -> jsonResponse(req, """{"code":0,"success":true,"data":{"balance":"66.60","tokenCoin":"8.80","integral":"200"}}""")
                    "/signin/todaySignIn" -> jsonResponse(req, """{"code":0,"success":true,"data":{"isSignIn":true}}""")
                    "/goods/latestUsed" -> jsonResponse(req, """{"code":0,"success":true,"data":[{"goodsId":"d1","goodsName":"饮水机","categoryCode":"04"}]}""")
                    "/order/list" -> jsonResponse(req, """{"code":0,"success":true,"data":{"list":[{"id":"ord1","orderNo":"ORD1","machineName":"饮水机","payPrice":"1.00"}],"total":1}}""")
                    else -> error("unexpected ${req.url.encodedPath}")
                }
            })
            .build()
        val qiekjRepo = QiekjRepository(
            http = qiekjHttp,
            tokenStore = qiekjTokenStore,
            cacheStore = EncryptedCacheStore(InMemoryCacheDao(), FakeCipher(), json),
        )
        val qiekjMs = measureNanoTime {
            val snap = qiekjRepo.refreshDashboard()
            assertEquals("66.60", snap.account.balanceYuan)
        } / 1_000_000.0

        // 3. WanxiaoCard refreshCard (4 HTTP calls @ 50ms RTT)
        val wanxiaoCalls = AtomicInteger(0)
        val wxSecrets = ConcurrentHashMap<String, String>().apply {
            put("wanxiao_token", "wx-token-bench")
            put("wanxiao_phone", "13800000001")
            put("wanxiao_card_enabled", "1")
        }
        val wxTokenStore = mockk<TokenStore>(relaxed = true).also {
            every { it.getSecret(any()) } answers { wxSecrets[firstArg()] }
            every { it.putSecret(any(), any()) } answers {
                val k = firstArg<String>()
                val v = secondArg<String?>()
                if (v == null) wxSecrets.remove(k) else wxSecrets[k] = v
            }
        }
        val wxAuth = mockk<AuthSessionController>(relaxed = true).also {
            every { it.currentCasAccountEpoch() } returns 1L
            every { it.casAccountEpoch } returns MutableStateFlow(1L)
        }
        val wxHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                wanxiaoCalls.incrementAndGet()
                Thread.sleep(SIMULATED_RTT_MS)
                val req = chain.request()
                val bodyBuf = okio.Buffer()
                req.body?.writeTo(bodyBuf)
                val formStr = bodyBuf.readUtf8()
                when {
                    formStr.contains("method=WX_BASE_INFO") -> jsonResponse(
                        req,
                        """{"code_":"0","body":{"_result":1,"data":{"name":"测试","outid":"20260001","schoolName":"吉安职业技术学院"}}}""",
                    )
                    formStr.contains("method=XYK_BASE_INFO") -> jsonResponse(
                        req,
                        """{"code_":"0","body":{"_result":1,"data":{"mainFare":"88.50","subsidyFare":"10.00","cardNo":"C100","outid":"20260001","name":"测试","status":"1"}}}""",
                    )
                    formStr.contains("method=XYK_TRADE_DETAIL") -> jsonResponse(
                        req,
                        """{"code_":"0","body":{"_result":1,"data":[{"journo":"J1","opfare":"-6.00","accdscrp":"食堂","termName":"一食堂","businessopdt":"2026-12-20 12:00:00","oddfare":"88.50","type":0}]}}""",
                    )
                    else -> error("unexpected wanxiao form: $formStr")
                }
            })
            .build()
        val wanxiaoRepo = WanxiaoCardRepository(
            baseHttp = wxHttp,
            cacheStore = EncryptedCacheStore(InMemoryCacheDao(), FakeCipher(), json),
            tokenStore = wxTokenStore,
            authSession = wxAuth,
        )
        // Wait briefly for WanxiaoCardRepository init IO coroutine to populate activeCacheTag
        delay(30)
        val wanxiaoMs = measureNanoTime {
            val snap = wanxiaoRepo.refreshCard()
            assertEquals(98.50, snap.totalBalance, 0.01)
        } / 1_000_000.0

        // 4. ZfSyncCoordinator refreshAcademicOnly (6 calls @ 50ms RTT)
        val zfCalls = AtomicInteger(0)
        val zfClient = mockk<ZfClient>(relaxed = true)
        coEvery { zfClient.fetchActiveTerm() } coAnswers {
            zfCalls.incrementAndGet(); delay(SIMULATED_RTT_MS); "2026-2027" to "3"
        }
        coEvery { zfClient.fetchOfficialCalendar(any(), any()) } coAnswers {
            zfCalls.incrementAndGet(); delay(SIMULATED_RTT_MS)
            ZfCalendarInfo(xnm = "2026", xqm = "3", startDate = "2026-09-01", endDate = "2027-01-15", totalWeeks = 18)
        }
        coEvery { zfClient.fetchStudentProfile() } coAnswers {
            zfCalls.incrementAndGet(); delay(SIMULATED_RTT_MS)
            ZfStudentProfile(name = "测试", studentId = "20260001", college = "人工智能学院")
        }
        coEvery { zfClient.fetchEnrolledCourses(any(), any()) } coAnswers {
            zfCalls.incrementAndGet(); delay(SIMULATED_RTT_MS); emptyList()
        }
        coEvery { zfClient.fetchEvalPendingCount() } coAnswers {
            zfCalls.incrementAndGet(); delay(SIMULATED_RTT_MS); 0
        }
        coEvery { zfClient.fetchAcademicWarnings() } coAnswers {
            zfCalls.incrementAndGet(); delay(SIMULATED_RTT_MS); emptyList()
        }
        val activeSem = Semester(1L, "2026-2027", 1, "2026-09-01", 18, true)
        val scheduleRepo = mockk<ScheduleRepository>(relaxed = true).also {
            every { it.semesters } returns MutableStateFlow(listOf(activeSem))
            coEvery { it.ensureBootstrap(any()) } returns activeSem
        }
        val zfInfoFlow = MutableStateFlow(
            AuthAccountInfo(
                initialized = true,
                casConnected = true,
                casAccountHint = "20260001",
                zfConnected = true,
                zfAccountHint = "20260001",
            ),
        )
        val zfAuth = mockk<AuthSessionController>(relaxed = true).also {
            every { it.accountInfo } returns zfInfoFlow
            every { it.currentCasAccountEpoch() } returns 1L
            every { it.currentZfAccountEpoch() } returns 1L
        }
        val zfCoordinator = ZfSyncCoordinator(
            zfClient = zfClient,
            scheduleRepository = scheduleRepo,
            cacheStore = EncryptedCacheStore(InMemoryCacheDao(), FakeCipher(), json),
            authSession = zfAuth,
            scheduleDao = mockk<ScheduleDao>(relaxed = true),
        )
        val zfMs = measureNanoTime {
            val (cal, prof) = zfCoordinator.refreshAcademicOnly()
            assertEquals(18, cal?.totalWeeks)
            assertEquals("测试", prof?.name)
        } / 1_000_000.0

        // 5. ScheduleEngine hot loop (28 courses/week -> layout + agendaOfDay)
        val tt = ScheduleDefaults.defaultTimeTable()
        val courses = (0 until 28).map { idx ->
            Course(
                id = idx.toLong() + 1L,
                name = "课程$idx",
                teacher = "教师$idx",
                room = "A${100 + idx}",
                day = (idx % 7) + 1,
                sections = listOf((idx % 4) * 2 + 1, (idx % 4) * 2 + 2),
                weeks = (1..18).toSet(),
                semesterId = 1L,
            )
        }
        val weekSessions = SessionExpander.sessionsInWeek(courses, activeSem, 3, tt)
        val daySessions = SessionExpander.sessionsOn(courses, activeSem, LocalDate.of(2026, 9, 14), tt)
        // Warmup
        repeat(500) {
            GridLayout.layout(weekSessions)
            NextCourseResolver.agendaOfDay(daySessions, LocalTime.of(10, 30))
        }
        val scheduleEngineMs = measureNanoTime {
            repeat(5_000) {
                val blocks = GridLayout.layout(weekSessions)
                val agenda = NextCourseResolver.agendaOfDay(daySessions, LocalTime.of(10, 30))
                assertTrue(blocks.isNotEmpty() && agenda.total >= 0)
            }
        } / 1_000_000.0

        // 6. QrDecoder real camera frame decode (640x480 Y-plane containing a real QR code)
        val w = 640
        val h = 480
        val qrPayload = "https://qiekj.com/device?goodsId=BENCH_1234567890"
        val matrix = QRCodeWriter().encode(qrPayload, BarcodeFormat.QR_CODE, 220, 220)
        val yPlane = ByteArray(w * h) { 0xE8.toByte() }
        val ox = (w - matrix.width) / 2
        val oy = (h - matrix.height) / 2
        for (my in 0 until matrix.height) {
            for (mx in 0 until matrix.width) {
                if (matrix[mx, my]) {
                    yPlane[(oy + my) * w + (ox + mx)] = 0x18.toByte()
                }
            }
        }
        // Warmup
        repeat(10) { assertEquals(qrPayload, QrDecoder.decodeCameraFrame(yPlane, w, h, w, 90)) }
        val qrDecodeMs = measureNanoTime {
            repeat(50) {
                assertEquals(qrPayload, QrDecoder.decodeCameraFrame(yPlane, w, h, w, 90))
            }
        } / 1_000_000.0

        println(
            buildString {
                appendLine("=== ANDROID PERFORMANCE BENCHMARK REPORT ===")
                appendLine("1. Qzxy refreshWalletAndBills (${qzxyCalls.get()} calls @ ${SIMULATED_RTT_MS}ms RTT): ${"%.1f".format(qzxyMs)} ms")
                appendLine("2. Qiekj refreshDashboard (${qiekjCalls.get()} calls @ ${SIMULATED_RTT_MS}ms RTT): ${"%.1f".format(qiekjMs)} ms")
                appendLine("3. Wanxiao refreshCard (${wanxiaoCalls.get()} calls @ ${SIMULATED_RTT_MS}ms RTT): ${"%.1f".format(wanxiaoMs)} ms")
                appendLine("4. ZfSync refreshAcademicOnly (${zfCalls.get()} calls @ ${SIMULATED_RTT_MS}ms RTT): ${"%.1f".format(zfMs)} ms")
                appendLine("5. ScheduleEngine (5000x layout+agenda): ${"%.1f".format(scheduleEngineMs)} ms")
                appendLine("6. QrDecoder (50x 640x480 camera frame decode): ${"%.1f".format(qrDecodeMs)} ms")
                appendLine("============================================")
            },
        )
    }
}
