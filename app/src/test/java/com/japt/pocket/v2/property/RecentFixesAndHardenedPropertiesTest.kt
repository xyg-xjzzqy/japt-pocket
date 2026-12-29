package com.japt.pocket.v2.property

import com.japt.pocket.v2.core.crypto.TextCipher
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.MorphIconEngine
import com.japt.pocket.v2.core.json.AppJson
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.auth.InMemorySharedPreferences
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.charging.ChargingParser
import com.japt.pocket.v2.data.charging.ChargingPayloadException
import com.japt.pocket.v2.data.charging.ChargingRepository
import com.japt.pocket.v2.data.db.EncryptedCacheDao
import com.japt.pocket.v2.data.db.EncryptedCacheEntity
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.electricity.ElectricityRepository
import com.japt.pocket.v2.data.update.AppUpdateProtocol
import com.japt.pocket.v2.data.zf.ZfClassroomBookingContext
import com.japt.pocket.v2.data.zf.ZfClassroomBookingParser
import com.japt.pocket.v2.data.zf.ZfClassroomBookingRequest
import com.japt.pocket.v2.data.zf.ZfGradeParser
import com.japt.pocket.v2.data.zf.ZfResponseChecks
import com.japt.pocket.v2.data.zf.ZfRoomParser
import com.japt.pocket.v2.data.zf.ZfRowsResult
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.charging.ChargingOutlet
import com.japt.pocket.v2.domain.charging.OutletAvailability
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.ScheduleDefaults
import com.japt.pocket.v2.domain.schedule.Semester
import com.japt.pocket.v2.domain.schedule.SessionExpander
import com.japt.pocket.v2.domain.schedule.TimeSlot
import com.japt.pocket.v2.domain.schedule.WeekCalculator
import com.japt.pocket.v2.domain.schedule.WeeksSpec
import io.kotest.property.Arb
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.double
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.string
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/**
 * 阶段 3 增量与加固属性测试：
 * 1. 把 docs/INVARIANTS.md 后续修复的 12 项缺陷升级为 300 次随机生成性质；
 * 2. 拉宽既有过窄生成器（极端跨度年份防 32 位截断、超出 Int.MAX_VALUE 的 SemVer、ABA 同 token 重签）；
 * 3. 验证阶段 1 缓存/零分配优化路径与参考实现严格语义等价。
 */
class RecentFixesAndHardenedPropertiesTest {

    @Test
    fun `AS-01 arbitrary unrelated keys with empty arrays never pass hasAnyArray`() {
        val unrelatedKeys = Arb.element(
            "foo", "bar", "meta", "errors", "warnings", "headers", "debug", "tags", "extra", "payload_meta",
        )
        val recognizedKeys = Arb.element("rows", "items", "list", "datas", "records", "kbList", "sjkList")
        forAll(unrelatedKeys, recognizedKeys) { badKey, goodKey ->
            val badRaw = """{"$badKey":[],"msg":"会话失效"}"""
            assertFalse(ZfResponseChecks.hasAnyArray(Json.parseToJsonElement(badRaw)))
            assertTrue(ZfGradeParser.parseChecked(badRaw) is ZfRowsResult.Failure)
            assertTrue(ZfRoomParser.parseChecked(badRaw) is ZfRowsResult.Failure)

            val goodRaw = """{"data":{"$goodKey":[]}}"""
            assertTrue(ZfResponseChecks.hasAnyArray(Json.parseToJsonElement(goodRaw)))
            assertTrue(ZfGradeParser.parseChecked(goodRaw) is ZfRowsResult.Data)
        }
    }

    @Test
    fun `AS-02 widened extreme year span weekOffset never silently truncates Long to Int`() {
        val startYears = Arb.int(1970..2035)
        val extremeYears = Arb.choice(
            Arb.int(45_000_000..999_999_999),
            Arb.int(-999_999_999..-45_000_000),
            Arb.int(1970..2035),
        )
        forAll(startYears, extremeYears) { y0, y1 ->
            val sem = Semester(
                id = 1L,
                name = "$y0-${y0 + 1}",
                term = 1,
                startDate = "%04d-09-01".format(y0),
                totalWeeks = 18,
                isActive = true,
            )
            val target = LocalDate.of(y1, 1, 15)
            val exact = ChronoUnit.WEEKS.between(
                WeekCalculator.mondayOf(sem.start!!),
                WeekCalculator.mondayOf(target),
            ) + 1L
            val offset = WeekCalculator.weekOffset(sem, target)
            if (exact !in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) {
                assertNull("overflowing week delta $exact must yield null", offset)
                assertEquals(0, WeekCalculator.weekOf(sem, target))
            } else {
                assertEquals(exact.toInt(), offset)
            }
        }
    }

    @Test
    fun `AS-08 non-positive totalWeeks never yields any teaching week or course session`() {
        val badTotals = Arb.int(-5000..0)
        val weeks = Arb.int(-5..30)
        forAll(badTotals, weeks) { total, week ->
            val sem = Semester(
                id = 1L,
                name = "2026-2027",
                term = 1,
                startDate = "2026-09-07",
                totalWeeks = total,
                isActive = true,
            )
            assertFalse(WeekCalculator.isTeachingWeek(sem, week))
            assertEquals(0, WeekCalculator.weekOf(sem, LocalDate.of(2026, 9, 7)))
            val course = Course(id = 1L, name = "高等数学", day = 1, sections = listOf(1, 2), weeks = setOf(1, 2))
            assertNull(SessionExpander.sessionOf(course, sem, week.coerceAtLeast(1), ScheduleDefaults.defaultTimeTable()))
        }
    }

    @Test
    fun `AS-03 non-finite and negative grade fields are always rejected as null`() {
        val badTokens = Arb.element("NaN", "-NaN", "Infinity", "-Infinity", "-0.1", "-10", "-999.5", "1e309", "-1e309")
        val goodScores = Arb.double(0.0..100.0)
        forAll(badTokens, badTokens, goodScores) { badScore, badGp, goodScore ->
            val raw = """
                {"rows":[
                  {"kcmc":"异常课","bfzcj":"$badScore","jd":"$badGp","xf":"-1.5"},
                  {"kcmc":"正常课","bfzcj":"${"%.2f".format(goodScore)}","jd":"3.5","xf":"2.0"}
                ]}
            """.trimIndent()
            val grades = ZfGradeParser.parse(raw)
            assertEquals(2, grades.size)
            assertNull(grades[0].score)
            assertNull(grades[0].gradePoint)
            assertNull(grades[0].credit)
            assertTrue(grades[1].score!!.isFinite() && grades[1].score!! >= 0.0)
        }
    }

    @Test
    fun `AS-05 classroom booking rejects any section list containing out-of-range indices`() {
        val validPart = Arb.list(Arb.int(1..20), 0..4)
        val invalidSection = Arb.choice(Arb.int(-100..0), Arb.int(21..200))
        val ctx = ZfClassroomBookingContext(
            xnm = "2026",
            xqm = "3",
            campusCode = "01",
            applicantId = "20260001",
            applicantDisplayName = "测试",
            contactPhone = "13800138000",
            collegeId = "0187",
            borrowType = "",
        )
        forAll(validPart, invalidSection) { good, bad ->
            val mixed = (good + bad).shuffled()
            val req = ZfClassroomBookingRequest(
                roomId = "room-1",
                xnm = "2026",
                xqm = "3",
                campusCode = "01",
                week = 1,
                dayOfWeek = 1,
                sections = mixed,
                reason = "自习",
                audience = "班级",
            )
            val threw = try {
                ZfClassroomBookingParser.buildSubmitFields(ctx, req)
                false
            } catch (_: IllegalArgumentException) {
                true
            }
            assertTrue("sections=$mixed must be rejected", threw)
        }
    }

    @Test
    fun `AS-07 negated room free phrases always beat positive free keywords`() {
        val prefix = Arb.element("", "当前", "状态：", "今日")
        val negated = Arb.element("非空闲", "不空闲", "无空闲", "未空闲", "非空教室", "不可用", "已占用")
        val suffix = Arb.element("", "（已预约）", "，空闲时可借", " - 占用")
        forAll(prefix, negated, suffix) { p, n, s ->
            assertEquals(false, ZfRoomParser.isFree("$p$n$s"))
        }
    }

    @Test
    fun `RT-08 compareSemVer satisfies total order even for segments exceeding Int MAX_VALUE`() {
        val bigA = Arb.long(0L..9_000_000_000_000L)
        val bigB = Arb.long(0L..9_000_000_000_000L)
        val major = Arb.int(0..9)
        forAll(major, bigA, bigB) { m, a, b ->
            val va = "$m.0.$a"
            val vb = "$m.0.$b"
            val cmp = AppUpdateProtocol.compareSemVer(va, vb)
            val rev = AppUpdateProtocol.compareSemVer(vb, va)
            assertEquals(a.compareTo(b), cmp.coerceIn(-1, 1))
            assertEquals(-cmp.coerceIn(-1, 1), rev.coerceIn(-1, 1))
        }
    }

    @Test
    fun `CHG-02 CHG-03 CHG-04 charging parser rejects overflowing longs signalless envelopes and failure hints`() {
        val badId = Arb.element("1e309", "-1e309", "1.9", "0.5", "NaN", "Infinity", "999999999999999999999")
        val badKey = Arb.element("foo", "bar", "result", "ok")
        val failWord = Arb.element("发送失败", "停止失败", "操作失败", "订单不存在", "异常")
        val outlet = ChargingOutlet("O-1", 1, "1号插座")

        forAll(badId, badKey, failWord) { idToken, key, failMsg ->
            val statusJson = """{"code":"1","data":{"outlet":{"vOutletNo":"O-1","iCurrentChargingRecordId":"$idToken","iState":1},"station":{"iHardWareState":"在线"}}}"""
            assertEquals(OutletAvailability.UNKNOWN, ChargingParser.parseOutletStatus(statusJson, outlet).availability)

            val signalless = """{"$key":"ok"}"""
            listOf(
                { ChargingParser.parseSmsSentMessage(signalless) },
                { ChargingParser.parseStopResult(signalless) },
                { ChargingParser.parseOpenResult(signalless) },
                { ChargingParser.parseSmsSentMessage("""{"code":"1","msg":"$failMsg"}""") },
                { ChargingParser.parseStopResult("""{"code":"1","msg":"$failMsg"}""") },
            ).forEach { block ->
                val failed = try {
                    block()
                    false
                } catch (_: ChargingPayloadException) {
                    true
                }
                assertTrue("Expected ChargingPayloadException", failed)
            }
        }
    }

    @Test
    fun `CHG-08 ABA same reissued token still isolates stale refreshAccount from new session`() {
        val mobilesA = Arb.int(1000..4999).map { "1380013$it" }
        val mobilesB = Arb.int(5000..9999).map { "1390013$it" }
        val sharedTokens = Arb.int(100000..999999).map { "reissued-tok-$it" }
        forAll(mobilesA, mobilesB, sharedTokens, attempts = 25) { mA, mB, sharedToken ->
            val store = TokenStore(InMemorySharedPreferences())
            store.putSecret(TokenStore.CHARGING_TOKEN_KEY, sharedToken)
            store.putSecret("issks_charge_mobile", mA)

            val refreshEntered = CompletableDeferred<Unit>()
            val allowRefreshReturn = CompletableDeferred<Unit>()
            val client = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    val body = if (req.url.encodedPath.endsWith("user/v1/userInfo")) {
                        refreshEntered.complete(Unit)
                        runBlocking { allowRefreshReturn.await() }
                        """{"code":"1","data":{"userMobile":"$mA","funds":2.0}}"""
                    } else {
                        """{"code":"1","data":{"token":"$sharedToken","mobile":"$mB"}}"""
                    }
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
                        .build()
                }
                .build()

            val repo = ChargingRepository(store, client, "https://wemp.issks.com".toHttpUrl())
            runBlocking {
                val stale = async { runCatching { repo.refreshAccount() } }
                refreshEntered.await()
                repo.clearSession()
                repo.loginWithSms(mB, "123456")
                allowRefreshReturn.complete(Unit)
                stale.await()
            }
            assertEquals(mB, repo.savedMobile())
        }
    }

    @Test
    fun `ELE-ACCT-01 defaultStudentAccount never leaks unrelated ZF hint when CAS hint absent`() {
        val zfHint = Arb.int(100000..999999).map { "2026$it" }
        val casHint = Arb.choice(Arb.constant<String?>(null), Arb.constant("   "), Arb.int(100000..999999).map { "2025$it" })
        forAll(zfHint, casHint) { zf, cas ->
            val store = TokenStore(InMemorySharedPreferences())
            store.zfAccountHint = zf
            store.casAccountHint = cas
            val auth = mockk<AuthSessionController>()
            every { auth.currentCasAccountEpoch() } returns 1L
            val cache = mockk<EncryptedCacheStore>(relaxed = true)
            val repo = ElectricityRepository(OkHttpClient(), cache, store, auth)

            val expected = cas?.trim().orEmpty()
            assertEquals(expected, repo.defaultStudentAccount())
        }
    }

    @Test
    fun `Stage1 TimeSlot parseHm zero-regex scanner matches reference regex across arbitrary inputs`() {
        val hours = Arb.int(-3..29)
        val mins = Arb.int(-3..69)
        val pad = Arb.element("", " ", "\t")
        val suffix = Arb.element("", ":00", " 上午", "x")
        val refRegex = Regex("^(\\d{1,2}):(\\d{2})")
        forAll(hours, mins, pad, suffix) { h, m, p, s ->
            val raw = "$p$h:${"%02d".format(abs(m))}$s"
            val expected = refRegex.find(raw.trim())?.let { match ->
                val hh = match.groupValues[1].toIntOrNull()
                val mm = match.groupValues[2].toIntOrNull()
                if (hh != null && mm != null && hh in 0..23 && mm in 0..59) LocalTime.of(hh, mm) else null
            }
            assertEquals("raw='$raw'", expected, TimeSlot.parseHm(raw))
        }
    }

    @Test
    fun `Stage1 WeeksSpec cached parse is deterministic and idempotent across messy specs`() {
        val from = Arb.int(1..20)
        val to = Arb.int(1..24)
        val parity = Arb.element("", "单", "双", "(单周)", "（双）")
        val sep = Arb.element("-", "～", "至", " - ")
        forAll(from, to, parity, sep) { a, b, p, s ->
            val raw = "第$a$s${b}周$p"
            val first = WeeksSpec.parse(raw)
            val second = WeeksSpec.parse(raw)
            assertEquals(first, second)
            assertTrue(first.all { it in 1..WeeksSpec.MAX_WEEK })
        }
    }

    @Test
    fun `Stage1 MorphIconEngine evaluateInto matches evaluate bit-for-bit`() {
        val glyphs = listOf(AppIcons.Timer, AppIcons.Check, AppIcons.ContentCopy, AppIcons.Settings, AppIcons.Bolt, AppIcons.School)
        val fromArb = Arb.element(glyphs)
        val toArb = Arb.element(glyphs)
        val tArb = Arb.double(-0.15..1.15)
        forAll(fromArb, toArb, tArb) { from, to, td ->
            val t = td.toFloat()
            val plan = MorphIconEngine.planMorph(from, to)
            val ref = MorphIconEngine.evaluate(plan, t)
            val scratch = FloatArray(MorphIconEngine.SAMPLE_COUNT * 2)
            var idx = 0
            MorphIconEngine.evaluateInto(plan, t, scratch) { pts, n, closed, fillable, len, alpha ->
                val expected = ref[idx++]
                assertEquals(expected.pointCount, n)
                assertEquals(expected.closed, closed)
                assertEquals(expected.fillable, fillable)
                assertEquals(expected.length, len, 1e-4f)
                assertEquals(expected.alpha, alpha, 1e-6f)
                for (i in 0 until n * 2) {
                    assertEquals(expected.points[i], pts[i], 1e-5f)
                }
            }
            assertEquals(ref.size, idx)
        }
    }

    @Serializable
    private data class CacheModelVal(val n: Int, val tag: String)

    private class SimpleCipher : TextCipher {
        override fun encrypt(plainText: String): String = "E:$plainText"
        override fun decrypt(cipherText: String): String? =
            if (cipherText.startsWith("E:")) cipherText.removePrefix("E:") else null
    }

    private class MemDao : EncryptedCacheDao {
        private val state = MutableStateFlow<Map<String, EncryptedCacheEntity>>(emptyMap())
        override fun observe(key: String): Flow<EncryptedCacheEntity?> = state.map { it[key] }
        override suspend fun get(key: String): EncryptedCacheEntity? = state.value[key]
        override suspend fun upsert(entity: EncryptedCacheEntity) { state.value = state.value + (entity.cacheKey to entity) }
        override suspend fun delete(key: String) { state.value = state.value - key }
        override suspend fun deleteByOwner(ownerAuth: String) { state.value = state.value.filterValues { it.ownerAuth != ownerAuth } }
        override suspend fun deleteAll() { state.value = emptyMap() }
        override fun observeCount(): Flow<Int> = state.map { it.size }
    }

    @Test
    fun `Stage1 EncryptedCacheStore decode cache stays 100pct coherent with ground truth across mutations and direct DAO writes`() {
        val opArb = Arb.list(Arb.int(0..5), 10..25)
        val keyArb = Arb.list(Arb.element("k1", "k2", "k3"), 10..25)
        val valArb = Arb.list(Arb.int(1..999), 10..25)
        forAll(opArb, keyArb, valArb, attempts = 100) { ops, keys, vals ->
            val dao = MemDao()
            val cipher = SimpleCipher()
            val store = EncryptedCacheStore(dao, cipher, AppJson.Lenient)
            val model = mutableMapOf<String, Pair<AuthKind?, CacheModelVal>>()
            val len = minOf(ops.size, keys.size, vals.size)
            for (i in 0 until len) {
                val key = keys[i]
                val v = CacheModelVal(vals[i], "t$i")
                val owner = when (vals[i] % 3) {
                    0 -> AuthKind.CAS
                    1 -> AuthKind.ZF
                    else -> null
                }
                when (ops[i]) {
                    0, 1 -> {
                        store.put(key, owner, v, CacheModelVal.serializer(), i.toLong() + 1L)
                        model[key] = owner to v
                    }
                    2 -> {
                        store.clearKey(key)
                        model.remove(key)
                    }
                    3 -> {
                        val targetOwner = if (vals[i] % 2 == 0) AuthKind.CAS else AuthKind.ZF
                        store.clearOwner(targetOwner)
                        model.entries.removeIf { it.value.first == targetOwner }
                    }
                    4 -> {
                        // Out-of-band direct DAO write must NEVER return stale decoded cache!
                        val raw = AppJson.Lenient.encodeToString(CacheModelVal.serializer(), v)
                        dao.upsert(
                            EncryptedCacheEntity(
                                cacheKey = key,
                                ownerAuth = owner?.name ?: EncryptedCacheStore.OWNER_PUBLIC,
                                cipherText = cipher.encrypt(raw),
                                updatedAtMillis = i.toLong() + 100L,
                            ),
                        )
                        model[key] = owner to v
                    }
                    5 -> {
                        store.clearAll()
                        model.clear()
                    }
                }
                for (checkKey in listOf("k1", "k2", "k3")) {
                    val actual = store.get(checkKey, CacheModelVal.serializer())?.value
                    val expected = model[checkKey]?.second
                    assertEquals("Mismatch on key=$checkKey step=$i", expected, actual)
                }
            }
        }
    }
}
