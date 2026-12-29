package com.japt.pocket.v2

import com.aggapp.platform.pdd.PddAdapter
import com.aggapp.platform.taobao.TaobaoAdapter
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.auth.InMemorySharedPreferences
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.bpm.BpmField
import com.japt.pocket.v2.data.bpm.BpmFieldKind
import com.japt.pocket.v2.data.bpm.BpmFormParser
import com.japt.pocket.v2.data.bpm.BpmLeaveForm
import com.japt.pocket.v2.data.bus.BusRepository
import com.japt.pocket.v2.data.charging.ChargingParser
import com.japt.pocket.v2.data.charging.ChargingPayloadException
import com.japt.pocket.v2.data.charging.ChargingRepository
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
import com.japt.pocket.v2.domain.charging.ChargingOutlet
import com.japt.pocket.v2.domain.charging.OutletAvailability
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.ScheduleDefaults
import com.japt.pocket.v2.domain.schedule.Semester
import com.japt.pocket.v2.domain.schedule.SessionExpander
import com.japt.pocket.v2.domain.schedule.WeekCalculator
import com.japt.pocket.v2.domain.traffic.BusQueryException
import com.japt.pocket.v2.domain.traffic.BusStation
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * 针对 `docs/INVARIANTS.md` 高风险开放项的回归单测。
 */
class InvariantsRegressionTest {

    @Test
    fun `AS-01 hasAnyArray ignores unrelated metadata arrays`() {
        val fakeEmpty = """{"foo":[],"msg":"会话失效"}"""
        assertFalse(ZfResponseChecks.hasAnyArray(Json.parseToJsonElement(fakeEmpty)))
        assertTrue(ZfGradeParser.parseChecked(fakeEmpty) is ZfRowsResult.Failure)
        assertTrue(ZfRoomParser.parseChecked(fakeEmpty) is ZfRowsResult.Failure)

        val genuineEmpty = """{"data":{"rows":[]}}"""
        assertTrue(ZfResponseChecks.hasAnyArray(Json.parseToJsonElement(genuineEmpty)))
        assertTrue(ZfGradeParser.parseChecked(genuineEmpty) is ZfRowsResult.Data)
    }

    @Test
    fun `AS-02 and AS-08 weekOffset rejects Long overflow and non-positive totalWeeks yields no teaching weeks`() {
        val zeroWeekSemester = Semester(
            id = 1L,
            name = "2026-2027",
            term = 1,
            startDate = "2026-09-07",
            totalWeeks = 0,
            isActive = true,
        )
        assertFalse(WeekCalculator.isTeachingWeek(zeroWeekSemester, 1))
        assertEquals(0, WeekCalculator.weekOf(zeroWeekSemester, LocalDate.of(2026, 9, 7)))
        val course = Course(id = 1L, name = "高等数学", day = 1, sections = listOf(1, 2), weeks = setOf(1))
        assertNull(SessionExpander.sessionOf(course, zeroWeekSemester, 1, ScheduleDefaults.defaultTimeTable()))

        val ancientStart = Semester(
            id = 2L,
            name = "1970-1971",
            term = 1,
            startDate = "1970-01-05",
            totalWeeks = 18,
            isActive = true,
        )
        // 极端日期跨度导致周差超过 Int.MAX_VALUE 时，不得截断回绕成有效教学周。
        val farFuture = LocalDate.of(999_999_999, 1, 1)
        assertNull(WeekCalculator.weekOffset(ancientStart, farFuture))
        assertEquals(0, WeekCalculator.weekOf(ancientStart, farFuture))
    }

    @Test
    fun `AS-03 grade parser rejects non-finite and negative numeric strings`() {
        val raw = """
            {"rows":[
              {"kcmc":"课程A","bfzcj":"NaN","jd":"Infinity","xf":"-2.0"},
              {"kcmc":"课程B","bfzcj":"-10","jd":"-1.5","xf":"NaN"},
              {"kcmc":"课程C","bfzcj":"88.5","jd":"3.8","xf":"3.0"}
            ]}
        """.trimIndent()
        val grades = ZfGradeParser.parse(raw)
        assertEquals(3, grades.size)
        assertNull(grades[0].score)
        assertNull(grades[0].gradePoint)
        assertNull(grades[0].credit)
        assertNull(grades[1].score)
        assertNull(grades[1].gradePoint)
        assertNull(grades[1].credit)
        assertEquals(88.5, grades[2].score!!, 1e-6)
        assertEquals(3.8, grades[2].gradePoint!!, 1e-6)
        assertEquals(3.0, grades[2].credit!!, 1e-6)
    }

    @Test
    fun `AS-05 classroom booking rejects mixed valid and out-of-range sections`() {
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
        val req = ZfClassroomBookingRequest(
            roomId = "room-1",
            xnm = "2026",
            xqm = "3",
            campusCode = "01",
            week = 1,
            dayOfWeek = 1,
            sections = listOf(1, 21),
            reason = "自习",
            audience = "班级",
        )
        assertThrows(IllegalArgumentException::class.java) {
            ZfClassroomBookingParser.buildSubmitFields(ctx, req)
        }
    }

    @Test
    fun `AS-07 room isFree handles negated free phrases before positive free match`() {
        listOf("非空闲", "不空闲", "无空闲", "未空闲", "非空教室", "不可用").forEach { status ->
            assertEquals("status=$status must be false", false, ZfRoomParser.isFree(status))
        }
        listOf("空闲", "未占用", "无人", "空教室", "可用").forEach { status ->
            assertEquals("status=$status must be true", true, ZfRoomParser.isFree(status))
        }
    }

    @Test
    fun `RT-08 compareSemVer handles numeric segments larger than Int MAX_VALUE`() {
        assertTrue(AppUpdateProtocol.compareSemVer("2.3.2147483648", "2.3.2") > 0)
        assertTrue(AppUpdateProtocol.compareSemVer("2.3.2", "2.3.2147483648") < 0)
        assertTrue(AppUpdateProtocol.compareSemVer("2.3.0-rc.2147483648", "2.3.0-rc.2") > 0)
    }

    @Test
    fun `CHG-02 CHG-03 CHG-04 charging parser rejects overflowing longs signalless envelopes and failure messages`() {
        // CHG-02: fractional or overflowing long fields must not saturate or truncate
        val outlet = ChargingOutlet("O-1", 1, "1号插座")
        val overflowRaw = """
            {"code":"1","data":{
              "outlet":{"vOutletNo":"O-1","iCurrentChargingRecordId":"1e309","iState":1},
              "station":{"iHardWareState":"在线"}
            }}
        """.trimIndent()
        assertEquals(OutletAvailability.UNKNOWN, ChargingParser.parseOutletStatus(overflowRaw, outlet).availability)

        val fractionalRaw = """
            {"code":"1","data":{
              "outlet":{"vOutletNo":"O-1","iCurrentChargingRecordId":"1.9","iState":1},
              "station":{"iHardWareState":"在线"}
            }}
        """.trimIndent()
        assertEquals(OutletAvailability.UNKNOWN, ChargingParser.parseOutletStatus(fractionalRaw, outlet).availability)

        // CHG-03: envelope without code or success=true must fail
        assertThrows(ChargingPayloadException::class.java) { ChargingParser.parseSmsSentMessage("{}") }
        assertThrows(ChargingPayloadException::class.java) { ChargingParser.parseStopResult("""{"foo":"bar"}""") }
        assertThrows(ChargingPayloadException::class.java) { ChargingParser.parseOpenResult("{}") }

        // CHG-04: explicit failure messages inside code=1 envelopes must throw
        assertThrows(ChargingPayloadException::class.java) {
            ChargingParser.parseSmsSentMessage("""{"code":"1","msg":"验证码发送失败"}""")
        }
        assertThrows(ChargingPayloadException::class.java) {
            ChargingParser.parseStopResult("""{"code":"1","msg":"停止失败"}""")
        }
        assertThrows(ChargingPayloadException::class.java) {
            ChargingParser.parseStopResult("""{"code":"1","data":{"state":false,"message":"订单不存在"}}""")
        }
    }

    @Test
    fun `CHG-08 stale refreshAccount cannot overwrite mobile when same token is reissued after clearSession`() = runBlocking {
        val store = TokenStore(InMemorySharedPreferences())
        val sharedToken = "reissued-token-123456"
        store.putSecret(TokenStore.CHARGING_TOKEN_KEY, sharedToken)
        store.putSecret("issks_charge_mobile", "13800138000")

        val refreshEntered = CompletableDeferred<Unit>()
        val allowRefreshReturn = CompletableDeferred<Unit>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val body = when {
                    req.url.encodedPath.endsWith("user/v1/userInfo") -> {
                        refreshEntered.complete(Unit)
                        runBlocking { allowRefreshReturn.await() }
                        """{"code":"1","data":{"userMobile":"13800138000","funds":1.0}}"""
                    }
                    else -> """{"code":"1","data":{"token":"$sharedToken","mobile":"13900139000"}}"""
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
        val staleRefresh = async { runCatching { repo.refreshAccount() } }
        refreshEntered.await()

        // 退出并用另一手机号重登，但服务端恰巧签发了相同的 token（ABA）。
        repo.clearSession()
        repo.loginWithSms("13900139000", "123456")
        assertEquals("13900139000", repo.savedMobile())

        allowRefreshReturn.complete(Unit)
        staleRefresh.await()

        assertEquals("旧代次的 refreshAccount 不得在 ABA 令牌下回写旧手机号", "13900139000", repo.savedMobile())
    }

    @Test
    fun `ELE-ACCT-01 defaultStudentAccount does not fall back to unrelated ZF account`() {
        val store = TokenStore(InMemorySharedPreferences())
        store.zfAccountHint = "20269999"
        store.casAccountHint = null
        val auth = mockk<AuthSessionController>()
        every { auth.currentCasAccountEpoch() } returns 1L
        val cache = mockk<EncryptedCacheStore>(relaxed = true)
        val repo = ElectricityRepository(OkHttpClient(), cache, store, auth)

        assertEquals("", repo.defaultStudentAccount())

        store.casAccountHint = "20260001"
        assertEquals("20260001", repo.defaultStudentAccount())
    }

    @Test
    fun `PB-03 Pdd and Taobao strict datetime parser rejects invalid calendar dates and trailing garbage`() {
        assertNull(PddAdapter.parseStrictDateTime("2026-02-31 10:00:00"))
        assertNull(PddAdapter.parseStrictDateTime("2026-03-01 10:00:00xyz"))
        assertNull(TaobaoAdapter.parseStrictDateTime("2026-02-30 12:00:00"))
        assertNull(TaobaoAdapter.parseStrictDateTime("2026-03-01 12:00:00 trailing"))
        assertTrue((PddAdapter.parseStrictDateTime("2026-09-26 10:45:00") ?: 0L) > 0L)
        assertTrue((TaobaoAdapter.parseStrictDateTime("2026-09-27 16:45:14") ?: 0L) > 0L)
    }

    @Test
    fun `BPM-DAYS-01 auditSubmission rejects zero negative non-numeric and excessive leave days`() {
        val daysField = BpmField(
            key = "qjts",
            label = "请假天数",
            kind = BpmFieldKind.NUMBER,
            required = true,
            value = "",
        )
        val form = BpmLeaveForm(
            processId = "proc-leave-1",
            title = "学生请假",
            fields = listOf(daysField),
        )
        listOf("0", "-1", "999", "abc", "NaN").forEach { bad ->
            val audit = BpmFormParser.auditSubmission(form, mapOf("qjts" to bad))
            assertFalse("bad leave days '$bad' must block submission", audit.canSubmit)
            assertTrue(audit.blockers.isNotEmpty())
        }
        val okAudit = BpmFormParser.auditSubmission(form, mapOf("qjts" to "2.5"))
        assertTrue("valid leave days must pass audit", okAudit.canSubmit)
    }

    @Test
    fun `PB-04 BusRepository rejects missing (0,0) or non-finite coordinates before querying nearlines`() = runBlocking {
        val repo = BusRepository(OkHttpClient())
        listOf(
            BusStation(id = "s1", name = "无坐标站", lat = 0.0, lng = 0.0),
            BusStation(id = "s2", name = "NaN站", lat = Double.NaN, lng = 114.9),
            BusStation(id = "s3", name = "越界站", lat = 95.0, lng = 114.9),
        ).forEach { badStation ->
            val failed = try {
                repo.loadStationLines("0796", badStation)
                false
            } catch (_: BusQueryException) {
                true
            }
            assertTrue("invalid station coords $badStation must be rejected locally", failed)
        }
    }
}
