package com.japt.pocket.v2.property

import com.japt.pocket.v2.data.auth.InMemorySharedPreferences
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.charging.ChargingParser
import com.japt.pocket.v2.data.charging.ChargingPayloadException
import com.japt.pocket.v2.data.charging.ChargingRepository
import com.japt.pocket.v2.data.charging.buildChargingSliderPayload
import com.japt.pocket.v2.domain.charging.ChargingAccount
import com.japt.pocket.v2.domain.charging.ChargingActionResult
import com.japt.pocket.v2.domain.charging.ChargingException
import com.japt.pocket.v2.domain.charging.ChargingGateway
import com.japt.pocket.v2.domain.charging.ChargingLocationSource
import com.japt.pocket.v2.domain.charging.ChargingNearbyPage
import com.japt.pocket.v2.domain.charging.ChargingOutlet
import com.japt.pocket.v2.domain.charging.ChargingOutletStatus
import com.japt.pocket.v2.domain.charging.ChargingSliderAnswer
import com.japt.pocket.v2.domain.charging.ChargingSliderCaptcha
import com.japt.pocket.v2.domain.charging.ChargingSliderPoint
import com.japt.pocket.v2.domain.charging.ChargingStation
import com.japt.pocket.v2.domain.charging.GeoPoint
import com.japt.pocket.v2.domain.charging.OutletAvailability
import com.japt.pocket.v2.feature.charging.ChargingLoginState
import com.japt.pocket.v2.feature.charging.ChargingViewModel
import com.japt.pocket.v2.feature.charging.canRefreshChargingCaptcha
import com.japt.pocket.v2.feature.charging.formatChargingMoney
import com.japt.pocket.v2.feature.charging.maskChargingMobile
import io.kotest.property.Arb
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.filter
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicInteger

private const val MOBILE_KEY = "issks_charge_mobile"
private const val RECORD_KEY = "issks_charge_last_record"
private const val FALLBACK_REASON = "闪开充电暂时不可用，请稍后重试"
private const val START_FALLBACK_MESSAGE = "已发送启动指令，请确认插座状态"
private const val STOP_FALLBACK_MESSAGE = "已发送停止指令，请确认插座状态"
private const val DEFAULT_TOKEN = "property-token-123"

// ---------------------------------------------------------------------------
// Custom generators
// ---------------------------------------------------------------------------

private val arbRawChar: Arb<Char> = Arb.choice(
    Arb.constant('"'),
    Arb.constant('\\'),
    Arb.constant('\n'),
    Arb.constant('\r'),
    Arb.constant('\t'),
    Arb.constant('\u0000'),
    Arb.constant('{'),
    Arb.constant('}'),
    Arb.constant('['),
    Arb.constant(']'),
    Arb.constant(':'),
    Arb.constant(','),
    Arb.constant('/'),
    Arb.constant('<'),
    Arb.constant('>'),
    Arb.constant('a'),
    Arb.constant('1'),
    Arb.constant(' '),
    Arb.constant('中'),
)

/** Strings deliberately full of JSON metacharacters, quotes, newlines and NULs. */
private val arbRawString: Arb<String> = Arb.list(arbRawChar, 0..48)
    .map { chars -> chars.joinToString("") { it.toString() } }

private val arbValidMobile: Arb<String> = Arb.int(0, 99_999_999)
    .map { suffix -> "138" + suffix.toString().padStart(8, '0') }

/** Printable ASCII, 8..24 chars: the shape the production session-token guard accepts. */
private val arbToken: Arb<String> = Arb.list(Arb.int(33, 126), 8..24)
    .map { codes -> codes.joinToString("") { it.toChar().toString() } }

private val arbTokenPair: Arb<Pair<String, String>> = Arb.list(Arb.int(33, 126), 16..40)
    .map { codes ->
        val cut = codes.size / 2
        val first = codes.subList(0, cut).joinToString("") { it.toChar().toString() }
        val rawSecond = codes.subList(cut, codes.size).joinToString("") { it.toChar().toString() }
        val second = if (rawSecond == first) {
            val replacement = if (first.last() == '!') '?' else '!'
            rawSecond.dropLast(1) + replacement
        } else {
            rawSecond
        }
        first to second
    }

private val arbInvalidToken: Arb<String> = Arb.choice(
    Arb.list(Arb.int(97, 122), 0..7).map { codes -> codes.joinToString("") { it.toChar().toString() } },
    Arb.list(Arb.int(33, 126), 8..16).map { codes ->
        val text = codes.joinToString("") { it.toChar().toString() }
        text.take(4) + " " + text.drop(4)
    },
    Arb.constant("short"),
    Arb.constant("tab\tinside-token"),
    Arb.constant("中文token12345"),
    Arb.constant(""),
)

private val arbDisallowedCode: Arb<String> = Arb.choice(
    Arb.int(2, 9999).map { it.toString() }.filter { it != "200" },
    Arb.constant("-1"),
    Arb.constant("A0340"),
)

/** Non-blank server message with arbitrary escaping characters inside. */
private val arbServiceMessage: Arb<String> = arbRawString.map { raw -> "错误E:$raw" }

private val arbMessageOrEmpty: Arb<String> = Arb.choice(Arb.constant(""), arbRawString)

private val arbOutletNo: Arb<String> = arbRawString.map { raw -> "O:$raw" }

private val arbSentinel: Arb<String> = Arb.int(100_000, 999_999).map { "SECRET_TAG_$it" }

private val arbNonBlankMobileLike: Arb<String> = arbRawString.map { raw -> "M" + raw + "Z" }

private val arbPositiveRecordId: Arb<Long> = Arb.long(1L, 9_000_000_000L)

private val arbMoneyCents: Arb<Long> = Arb.long(0L, 99_999_999L)

private val arbMobileInput: Arb<String> = Arb.choice(
    arbValidMobile,
    arbValidMobile.map { mobile -> "  $mobile  " },
    Arb.constant(""),
    Arb.constant("1380013800"),
    Arb.constant("138001380000"),
    Arb.constant("23800138000"),
    Arb.constant("1380013800a"),
    Arb.constant("138 0013 8000"),
    Arb.constant(" \t "),
    Arb.list(Arb.int(48, 57), 0..10).map { codes -> codes.joinToString("") { it.toChar().toString() } },
)

private val arbCodeInput: Arb<String> = Arb.choice(
    Arb.int(0, 999_999).map { it.toString().padStart(6, '0') },
    Arb.int(0, 999_999).map { "  " + it.toString().padStart(6, '0') + "  " },
    Arb.constant(""),
    Arb.constant("   "),
    Arb.constant("\t\n"),
)

private val arbIdentityText: Arb<String> = Arb.list(
    Arb.choice(
        Arb.int(48, 57),
        Arb.int(65, 90),
        Arb.int(97, 122),
        Arb.int(0, 32),
        Arb.int(0x4e00, 0x4e10),
    ),
    0..16,
).map { codes -> codes.joinToString("") { it.toChar().toString() } }

private data class OperationPlan(
    val extraAttempts: Int,
    val succeed: Boolean,
    val closeSheet: Boolean,
    val authExpired: Boolean,
)

private val arbOperationPlan: Arb<OperationPlan> = Arb.int(0, 23).map { n ->
    OperationPlan(
        extraAttempts = 1 + (n % 3),
        succeed = ((n / 3) % 2) == 1,
        closeSheet = ((n / 6) % 2) == 1,
        authExpired = ((n / 12) % 2) == 1,
    )
}

private data class RepositoryOutletCase(
    val availability: OutletAvailability,
    val billingType: Int?,
    val planId: Long?,
    val safeFlag: Int?,
    val requestedSafe: Int,
)

private val arbRepositoryOutletCase: Arb<RepositoryOutletCase> = Arb.int(0, 107).map { n ->
    RepositoryOutletCase(
        availability = OutletAvailability.values()[n % 3],
        billingType = if ((n / 3) % 2 == 0) null else 1,
        planId = when ((n / 6) % 3) {
            0 -> null
            1 -> 0L
            else -> 212403L
        },
        safeFlag = when ((n / 18) % 3) {
            0 -> null
            1 -> 0
            else -> 1
        },
        requestedSafe = (n / 54) % 2,
    )
}

// ---------------------------------------------------------------------------
// Shared fixtures / helpers
// ---------------------------------------------------------------------------

private fun sampleCaptcha(id: String): ChargingSliderCaptcha = ChargingSliderCaptcha(
    id = id,
    backgroundBase64 = "QUFB",
    templateBase64 = "QkJC",
    backgroundWidth = 320,
    backgroundHeight = 160,
    templateWidth = 54,
    templateHeight = 54,
)

private fun sampleAnswer(captcha: ChargingSliderCaptcha): ChargingSliderAnswer = ChargingSliderAnswer(
    captcha = captcha,
    points = listOf(
        ChargingSliderPoint(x = 0, y = 0, type = "down", timestampMillis = 1_700_000_000_000L),
        ChargingSliderPoint(x = 96, y = 1, type = "move", timestampMillis = 1_700_000_000_120L),
        ChargingSliderPoint(x = 106, y = 0, type = "up", timestampMillis = 1_700_000_000_260L),
    ),
)

private fun sampleOutlet(
    outletNo: String = "OUTLET-1",
    serialNo: Int = 1,
    availability: OutletAvailability = OutletAvailability.AVAILABLE,
    recordId: Long? = null,
    isCurrentUserCharging: Boolean = false,
    billingType: Int? = 1,
    stationBillingTypeId: Long? = 212403L,
    safeOpenFlag: Int? = 1,
    hardwareOnline: Boolean? = true,
): ChargingOutletStatus = ChargingOutletStatus(
    outletNo = outletNo,
    serialNo = serialNo,
    name = "01号插座",
    availability = availability,
    recordId = recordId,
    isCurrentUserCharging = isCurrentUserCharging,
    billingType = billingType,
    stationBillingTypeId = stationBillingTypeId,
    safeOpenFlag = safeOpenFlag,
    hardwareOnline = hardwareOnline,
)

private fun expectPayloadFailure(block: () -> Unit): ChargingPayloadException {
    try {
        block()
    } catch (e: ChargingPayloadException) {
        return e
    }
    throw AssertionError("expected ChargingPayloadException")
}

private fun expectChargingFailure(block: () -> Unit): ChargingException {
    try {
        block()
    } catch (e: ChargingException) {
        return e
    }
    throw AssertionError("expected ChargingException")
}

private fun reasonOf(message: String): String =
    message.takeIf { it.isNotBlank() } ?: FALLBACK_REASON

private class FakeChargingGateway : ChargingGateway {
    var session: Boolean = false
    var savedMobileValue: String? = null
    var nearbyResult: ChargingNearbyPage = ChargingNearbyPage(0, emptyList())
    var accountResult: ChargingAccount? = null
    var loginResult: ChargingAccount? = null
    var accountGate: CompletableDeferred<Unit>? = null
    var sliderTokenResult: String = "slider-token-123456"
    var smsResult: String = "验证码已发送"
    var smsGate: CompletableDeferred<Unit>? = null
    var smsFailure: Exception? = null
    var startGate: CompletableDeferred<Unit>? = null
    var startFailure: Exception? = null
    var startResult: ChargingActionResult = ChargingActionResult("启动成功", 188L)
    var stopGate: CompletableDeferred<Unit>? = null
    var stopFailure: Exception? = null
    var stopResult: ChargingActionResult = ChargingActionResult("停止成功", 188L)

    var nearbyCalls: Int = 0
    var accountCalls: Int = 0
    var captchaCalls: Int = 0
    var clearSessionCalls: Int = 0
    val outletCalls = mutableListOf<Long>()
    val smsCalls = mutableListOf<Pair<String, String>>()
    val loginCalls = mutableListOf<Pair<String, String>>()
    val startCalls = mutableListOf<ChargingOutletStatus>()
    val stopCalls = mutableListOf<Long>()
    val outletGates = mutableMapOf<Long, CompletableDeferred<Unit>>()
    val outletResponses = mutableMapOf<Long, List<ChargingOutletStatus>>()
    var captchaProvider: (Int) -> ChargingSliderCaptcha = { call -> sampleCaptcha("captcha-$call") }

    override fun hasSession(): Boolean = session

    override fun savedMobile(): String? = savedMobileValue

    override fun clearSession() {
        clearSessionCalls++
        session = false
        savedMobileValue = null
    }

    override suspend fun nearby(locationWgs84: GeoPoint, page: Int, pageSize: Int): ChargingNearbyPage {
        nearbyCalls++
        return nearbyResult
    }

    override suspend fun loadOutletStatuses(stationId: Long): List<ChargingOutletStatus> {
        outletCalls += stationId
        outletGates[stationId]?.await()
        return outletResponses[stationId] ?: emptyList()
    }

    override suspend fun loadCaptcha(): ChargingSliderCaptcha {
        captchaCalls++
        return captchaProvider(captchaCalls)
    }

    override suspend fun verifySlider(answer: ChargingSliderAnswer): String = sliderTokenResult

    override suspend fun sendSmsCode(mobile: String, sliderToken: String): String {
        smsCalls += mobile to sliderToken
        smsGate?.await()
        smsFailure?.let { throw it }
        return smsResult
    }

    override suspend fun loginWithSms(mobile: String, smsCode: String): ChargingAccount {
        loginCalls += mobile to smsCode
        return loginResult ?: ChargingAccount(mobile = mobile, balanceYuan = 0.0)
    }

    override suspend fun refreshAccount(): ChargingAccount {
        accountCalls++
        accountGate?.await()
        return accountResult ?: ChargingAccount(mobile = savedMobileValue, balanceYuan = 0.0)
    }

    override suspend fun startCharging(
        outlet: ChargingOutletStatus,
        locationWgs84: GeoPoint?,
        safeOpenFlag: Int,
        sessionEpoch: Long,
    ): ChargingActionResult {
        startCalls += outlet
        startGate?.await()
        startFailure?.let { throw it }
        return startResult
    }

    override suspend fun stopCharging(recordId: Long, sessionEpoch: Long): ChargingActionResult {
        stopCalls += recordId
        stopGate?.await()
        stopFailure?.let { throw it }
        return stopResult
    }
}

private class FakeChargingLocationSource : ChargingLocationSource {
    override fun hasPermission(): Boolean = false
    override suspend fun currentLocation(): GeoPoint? = null
}

// ---------------------------------------------------------------------------
// Synthetic OkHttp transport for repository tests (no real network, no charging)
// ---------------------------------------------------------------------------

private data class SyntheticReply(val code: Int, val body: String)

private val syntheticLock = Any()
private val syntheticReplies = ArrayDeque<SyntheticReply>()
private val syntheticCallCount = AtomicInteger(0)
@Volatile
private var syntheticLastBody: String? = null

private fun resetSyntheticTransport() {
    synchronized(syntheticLock) {
        syntheticReplies.clear()
        syntheticCallCount.set(0)
        syntheticLastBody = null
    }
}

private fun enqueueSynthetic(code: Int, body: String) {
    synchronized(syntheticLock) {
        syntheticReplies.addLast(SyntheticReply(code, body))
    }
}

private val syntheticClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .addInterceptor { chain ->
            val request = chain.request()
            val buffer = okio.Buffer()
            request.body?.writeTo(buffer)
            val sent = buffer.readUtf8()
            val reply = synchronized(syntheticLock) {
                syntheticCallCount.incrementAndGet()
                syntheticLastBody = sent
                if (syntheticReplies.isEmpty()) SyntheticReply(200, "{}") else syntheticReplies.removeFirst()
            }
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(reply.code)
                .message(if (reply.code == 200) "OK" else "ERR")
                .body(reply.body.toResponseBody("application/json; charset=utf-8".toMediaType()))
                .build()
        }
        .build()
}

private val idleClient: OkHttpClient by lazy { OkHttpClient() }

private val chargingBaseUrl: HttpUrl = "https://wemp.issks.com".toHttpUrl()

private fun repositoryFor(
    token: String = DEFAULT_TOKEN,
    lastRecord: String? = "111",
): Pair<ChargingRepository, TokenStore> {
    val store = TokenStore(InMemorySharedPreferences())
    store.putSecret(TokenStore.CHARGING_TOKEN_KEY, token)
    store.putSecret(MOBILE_KEY, "13800138000")
    store.putSecret(RECORD_KEY, lastRecord)
    return ChargingRepository(store, syntheticClient, chargingBaseUrl) to store
}

// ---------------------------------------------------------------------------
// Properties
// ---------------------------------------------------------------------------

@OptIn(ExperimentalCoroutinesApi::class)
class ChargingPropertiesTest {

    private val mainDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun settle() {
        mainDispatcher.scheduler.advanceUntilIdle()
    }

    private fun runCurrent() {
        mainDispatcher.scheduler.runCurrent()
    }

    // 1. Any raw text is either parsed or reported as a typed payload error; nothing else escapes.
    @Test
    fun `arbitrary raw responses fail only as typed charging payload errors`() = forAll(arbRawString) { raw ->
        val outlet = ChargingOutlet(outletNo = "OUTLET-1", serialNo = 1, name = "1号插座")
        val parsers: List<() -> Any?> = listOf(
            { ChargingParser.parseNearby(raw) },
            { ChargingParser.parseStationOutlets(raw) },
            { ChargingParser.parseOutletStatus(raw, outlet) },
            { ChargingParser.parseSliderCaptcha(raw) },
            { ChargingParser.parseSliderToken(raw) },
            { ChargingParser.parseSmsSentMessage(raw) },
            { ChargingParser.parseLoginToken(raw) },
            { ChargingParser.parseLoginMobile(raw) },
            { ChargingParser.parseAccount(raw) },
            { ChargingParser.parseOpenResult(raw) },
            { ChargingParser.parseStopResult(raw) },
            // 登录响应同样不能靠 success=true 洗白未知错误码。
            { ChargingParser.parseLoginToken(raw) },
            { ChargingParser.parseLoginMobile(raw) },
        )
        parsers.forEachIndexed { index, parser ->
            try {
                parser()
            } catch (_: ChargingPayloadException) {
                // The documented failure mode.
            } catch (t: Throwable) {
                throw AssertionError("parser #$index escaped with ${t::class.java.name} for raw=<$raw>", t)
            }
        }
    }

    // 2. Error envelopes stay errors even when their body carries tempting success fields.
    @Test
    fun `disallowed envelopes never report success and keep server reason and code`() = forAll(
        arbDisallowedCode,
        arbServiceMessage,
        Arb.boolean(),
    ) { code, message, successFlag ->
        val raw = buildJsonObject {
            put("code", code)
            put("success", successFlag)
            put("msg", message)
            put(
                "data",
                buildJsonObject {
                    put("token", "must-not-be-accepted-12345")
                    put("userMobile", "13800138000")
                    put("funds", 9999.0)
                    put("recordId", 999)
                    put("state", true)
                    put("message", "假成功")
                    put("totalRows", 1)
                    put("elecStationData", buildJsonArray {
                        add(buildJsonObject {
                            put("stationId", 1)
                            put("stationName", "假站点")
                        })
                    })
                },
            )
        }.toString()
        val outlet = ChargingOutlet(outletNo = "OUTLET-1", serialNo = 1, name = "1号插座")
        val parsers: List<() -> Any?> = listOf(
            { ChargingParser.parseNearby(raw) },
            { ChargingParser.parseStationOutlets(raw) },
            { ChargingParser.parseOutletStatus(raw, outlet) },
            { ChargingParser.parseSliderCaptcha(raw) },
            { ChargingParser.parseSliderToken(raw) },
            { ChargingParser.parseSmsSentMessage(raw) },
            { ChargingParser.parseAccount(raw) },
            { ChargingParser.parseOpenResult(raw) },
            { ChargingParser.parseStopResult(raw) },
        )
        parsers.forEachIndexed { index, parser ->
            val error = expectPayloadFailure { parser() }
            assertEquals("parser #$index must surface server code", code, error.serverCode)
            assertEquals("parser #$index must surface server message", message.trim(), error.message)
        }
    }

    // 3. Login success flags and envelope shapes never rescue a malformed session token.
    @Test
    fun `login envelopes with malformed tokens are rejected`() = forAll(
        arbInvalidToken,
        arbValidMobile,
        Arb.int(0, 2),
    ) { invalidToken, mobile, shape ->
        val raw = when (shape) {
            0 -> buildJsonObject {
                put("code", "1")
                put("success", true)
                put("msg", "登录成功")
                put("data", buildJsonObject {
                    put("token", invalidToken)
                    put("mobile", mobile)
                })
            }.toString()

            1 -> buildJsonObject {
                put("code", "200")
                put("success", true)
                put("msg", "注册成功")
                put("data", invalidToken)
            }.toString()

            else -> buildJsonObject {
                put("code", "1")
                put("data", JsonNull)
                put("token", invalidToken)
                put("mobile", mobile)
            }.toString()
        }
        expectPayloadFailure { ChargingParser.parseLoginToken(raw) }
        expectPayloadFailure { ChargingParser.parseLoginMobile(raw) }
    }

    // 4. Explicit login failures (negative code or success=false) keep their reason and never yield a token.
    @Test
    fun `explicit login failure never yields a token`() = forAll(
        arbToken,
        arbServiceMessage,
        Arb.boolean(),
    ) { token, message, negativeCode ->
        val code = if (negativeCode) "-401" else "1"
        val raw = buildJsonObject {
            put("code", code)
            // Negative code with success=true, or success code with success=false: both are explicit failures.
            put("success", negativeCode)
            put("msg", message)
            put("data", buildJsonObject {
                put("token", token)
                put("mobile", "13800138000")
            })
        }.toString()
        val error = expectPayloadFailure { ChargingParser.parseLoginToken(raw) }
        assertEquals(message.trim(), error.message)
        assertEquals(code, error.serverCode)
        expectPayloadFailure { ChargingParser.parseLoginMobile(raw) }
    }

    // 5. Valid session tokens survive every known envelope shape (object, stringified, nested, bare, flat).
    @Test
    fun `valid login tokens round trip through every supported envelope shape`() = forAll(
        arbToken,
        arbValidMobile,
        Arb.int(0, 5),
    ) { token, mobile, shape ->
        val raw = when (shape) {
            0 -> buildJsonObject {
                put("code", "1")
                put("data", buildJsonObject {
                    put("token", token)
                    put("mobile", mobile)
                })
            }.toString()

            1 -> buildJsonObject {
                put("code", "0")
                put("success", true)
                put("msg", "注册成功")
                put("data", buildJsonObject {
                    put("token", token)
                    put("userMobile", mobile)
                })
            }.toString()

            2 -> buildJsonObject {
                put("code", "1")
                put("data", buildJsonObject {
                    put("token", token)
                    put("mobile", mobile)
                }.toString())
            }.toString()

            3 -> buildJsonObject {
                put("code", "1")
                put("data", buildJsonObject {
                    put("code", "1")
                    put("data", buildJsonObject {
                        put("token", token)
                        put("userMobile", mobile)
                    })
                })
            }.toString()

            4 -> buildJsonObject {
                put("code", "1")
                put("data", JsonNull)
                put("token", token)
                put("mobile", mobile)
            }.toString()

            else -> buildJsonObject {
                put("code", "200")
                put("success", true)
                put("msg", "注册成功")
                put("data", token)
            }.toString()
        }
        assertEquals(token, ChargingParser.parseLoginToken(raw))
        assertEquals(if (shape == 5) null else mobile, ChargingParser.parseLoginMobile(raw))
    }

    // 6. Outlet availability is derived conservatively from record id, switch state and hardware state.
    @Test
    fun `outlet availability is classified conservatively for arbitrary field shapes`() = forAll(
        Arb.int(0, 5),
        Arb.int(0, 4),
        Arb.int(0, 3),
    ) { recordKind, stateKind, hardwareKind ->
        val outletJson = buildJsonObject {
            when (recordKind) {
                0 -> Unit
                1 -> put("iCurrentChargingRecordId", 0)
                2 -> put("iCurrentChargingRecordId", 1588565802L)
                3 -> put("iCurrentChargingRecordId", -7)
                4 -> put("iCurrentChargingRecordId", "abc")
                else -> put("iCurrentChargingRecordId", JsonNull)
            }
            when (stateKind) {
                0 -> Unit
                1 -> put("iState", 0)
                2 -> put("iState", 1)
                3 -> put("iState", 2)
                else -> put("iState", "abc")
            }
        }
        val stationJson: JsonObject? = when (hardwareKind) {
            0 -> null
            1 -> buildJsonObject { put("iHardWareState", "在线") }
            2 -> buildJsonObject { put("iHardWareState", "离线") }
            else -> buildJsonObject { put("iHardWareState", "检修中") }
        }
        val raw = buildJsonObject {
            put("code", "1")
            put("data", buildJsonObject {
                put("outlet", outletJson)
                if (stationJson != null) put("station", stationJson)
            })
        }.toString()

        val recordId: Long? = when (recordKind) {
            1 -> 0L
            2 -> 1588565802L
            3 -> -7L
            else -> null
        }
        val switchOn: Boolean? = when (stateKind) {
            1 -> false
            2, 3 -> true
            else -> null
        }
        val hardwareOnline: Boolean? = when (hardwareKind) {
            1 -> true
            2 -> false
            else -> null
        }
        val expectedAvailability = when {
            recordId == null || hardwareOnline != true -> OutletAvailability.UNKNOWN
            recordId > 0L -> OutletAvailability.OCCUPIED
            recordId == 0L && switchOn == true -> OutletAvailability.AVAILABLE
            else -> OutletAvailability.UNKNOWN
        }
        val status = ChargingParser.parseOutletStatus(
            raw,
            ChargingOutlet(outletNo = "OUTLET-1", serialNo = 1, name = "1号插座"),
        )
        assertEquals(expectedAvailability, status.availability)
        assertEquals(recordId?.takeIf { it > 0L }, status.recordId)
        assertEquals(hardwareOnline, status.hardwareOnline)
    }

    // 7. Negative / non-finite outlet telemetry is dropped instead of rendered as money or time.
    @Test
    fun `negative or non finite outlet telemetry is dropped`() = forAll(
        Arb.int(0, 3),
        Arb.int(0, 4),
        Arb.int(0, 3),
    ) { minutesKind, feeKind, safeKind ->
        val minutesElement = when (minutesKind) {
            0 -> JsonPrimitive(-5)
            1 -> JsonPrimitive(0)
            2 -> JsonPrimitive(210)
            else -> JsonPrimitive(3_000_000_000L)
        }
        val feeText = listOf("-1.5", "0.91", "NaN", "Infinity", "abc")[feeKind]
        val safeText = listOf("-0.10", "0.09", "abc", "Infinity")[safeKind]
        val raw = buildJsonObject {
            put("code", "1")
            put("data", buildJsonObject {
                put("outlet", buildJsonObject {
                    put("iCurrentChargingRecordId", 0)
                    put("iState", 1)
                })
                put("usedmin", minutesElement)
                put("usedfee", feeText)
                put("safeOpenFee", safeText)
            })
        }.toString()

        val expectedMinutes: Int? = when (minutesKind) {
            0 -> null
            1 -> 0
            2 -> 210
            else -> null
        }
        val expectedFee: Double? = when (feeKind) {
            1 -> 0.91
            else -> null
        }
        val expectedSafeFee: Double? = when (safeKind) {
            1 -> 0.09
            else -> null
        }
        val status = ChargingParser.parseOutletStatus(
            raw,
            ChargingOutlet(outletNo = "OUTLET-1", serialNo = 1, name = "1号插座"),
        )
        assertEquals(expectedMinutes, status.usedMinutes)
        assertEquals(expectedFee, status.usedFeeYuan)
        assertEquals(expectedSafeFee, status.safeOpenFeeYuan)
        assertTrue(status.usedMinutes == null || status.usedMinutes!! >= 0)
        assertTrue(
            status.usedFeeYuan == null ||
                (status.usedFeeYuan!!.isFinite() && status.usedFeeYuan!! >= 0.0),
        )
        assertTrue(
            status.safeOpenFeeYuan == null ||
                (status.safeOpenFeeYuan!!.isFinite() && status.safeOpenFeeYuan!! >= 0.0),
        )
    }

    // 8. Billing plan is the explicitly default bill, else the first; ids are never fabricated.
    @Test
    fun `outlet billing plan follows official default or first without fabricating ids`() = forAll(
        Arb.list(Arb.int(0, 35), 0..4),
    ) { codes ->
        val bills = buildJsonArray {
            codes.forEach { code ->
                add(buildJsonObject {
                    when (code % 3) {
                        0 -> put("billingType", 1)
                        1 -> put("billingType", 2)
                        else -> Unit
                    }
                    when ((code / 3) % 3) {
                        0 -> Unit
                        1 -> put("stationBillingTypeId", 100L + code)
                        else -> put("stationBillingTypeId", 0)
                    }
                    when ((code / 9) % 2) {
                        0 -> Unit
                        else -> put("isDefaultBilling", if (code % 2 == 0) 1 else 0)
                    }
                })
            }
        }
        val raw = buildJsonObject {
            put("code", "1")
            put("data", buildJsonObject {
                put("outlet", buildJsonObject {
                    put("iCurrentChargingRecordId", 1588565802)
                    put("iState", 1)
                })
                put("billListDtoList", bills)
            })
        }.toString()

        val parsedBills = bills.map { it.jsonObject }
        val selected = parsedBills.firstOrNull {
            it["isDefaultBilling"]?.jsonPrimitive?.content?.toIntOrNull() == 1
        } ?: parsedBills.firstOrNull()
        val expectedBillingType = selected?.get("billingType")?.jsonPrimitive?.content?.toIntOrNull()
        val expectedPlanId = selected?.get("stationBillingTypeId")?.jsonPrimitive?.content?.toLongOrNull()
            ?.takeIf { it > 0L }
        val status = ChargingParser.parseOutletStatus(
            raw,
            ChargingOutlet(outletNo = "OUTLET-1", serialNo = 1, name = "1号插座"),
        )
        assertEquals(expectedBillingType, status.billingType)
        assertEquals(expectedPlanId, status.stationBillingTypeId)
        assertTrue(status.stationBillingTypeId == null || status.stationBillingTypeId!! > 0L)
    }

    // 9. Slider payload: arbitrary captcha id and point types round-trip; track times are relative and non-negative.
    @Test
    fun `slider payload escapes arbitrary text and normalizes track timing`() = forAll(
        arbRawString,
        Arb.list(arbRawString, 0..4),
        Arb.list(Arb.long(), 0..4),
        Arb.list(Arb.int(-500, 500), 0..6),
    ) { captchaId, types, timestamps, coordinates ->
        val captcha = sampleCaptcha(captchaId)
        val count = minOf(types.size, timestamps.size)
        val points = (0 until count).map { index ->
            ChargingSliderPoint(
                x = coordinates.getOrElse(index * 2) { 0 },
                y = coordinates.getOrElse(index * 2 + 1) { 0 },
                type = types[index],
                timestampMillis = timestamps[index],
            )
        }
        val renderedBgWidth = coordinates.getOrElse(0) { 0 }
        val renderedBgHeight = coordinates.getOrElse(1) { 0 }
        val renderedTemplateWidth = coordinates.getOrElse(2) { 0 }
        val renderedTemplateHeight = coordinates.getOrElse(3) { 0 }
        val answer = ChargingSliderAnswer(
            captcha = captcha,
            points = points,
            renderedBackgroundWidth = renderedBgWidth,
            renderedBackgroundHeight = renderedBgHeight,
            renderedTemplateWidth = renderedTemplateWidth,
            renderedTemplateHeight = renderedTemplateHeight,
        )

        val payload = buildChargingSliderPayload(answer)
        val parsed = Json.parseToJsonElement(payload.toString()).jsonObject
        assertEquals(captchaId, parsed.getValue("id").jsonPrimitive.content)
        val data = parsed.getValue("data").jsonObject
        assertEquals(renderedBgWidth.takeIf { it > 0 } ?: 320, data.getValue("bgImageWidth").jsonPrimitive.content.toInt())
        assertEquals(renderedBgHeight.takeIf { it > 0 } ?: 160, data.getValue("bgImageHeight").jsonPrimitive.content.toInt())
        assertEquals(renderedTemplateWidth.takeIf { it > 0 } ?: 54, data.getValue("templateImageWidth").jsonPrimitive.content.toInt())
        assertEquals(renderedTemplateHeight.takeIf { it > 0 } ?: 54, data.getValue("templateImageHeight").jsonPrimitive.content.toInt())
        val startTime = points.firstOrNull()?.timestampMillis ?: 0L
        val stopTime = points.lastOrNull()?.timestampMillis ?: startTime
        assertEquals(startTime, data.getValue("startTime").jsonPrimitive.content.toLong())
        assertEquals(stopTime, data.getValue("stopTime").jsonPrimitive.content.toLong())
        val track = data.getValue("trackList").jsonArray
        assertEquals(points.size, track.size)
        track.forEachIndexed { index, element ->
            val trackPoint = element.jsonObject
            val point = points[index]
            assertEquals(point.x, trackPoint.getValue("x").jsonPrimitive.content.toInt())
            assertEquals(point.y, trackPoint.getValue("y").jsonPrimitive.content.toInt())
            assertEquals(point.type, trackPoint.getValue("type").jsonPrimitive.content)
            val expectedOffset = (point.timestampMillis - startTime).coerceAtLeast(0L)
            assertEquals(expectedOffset, trackPoint.getValue("t").jsonPrimitive.content.toLong())
            assertTrue(trackPoint.getValue("t").jsonPrimitive.content.toLong() >= 0L)
        }
        if (points.isNotEmpty()) {
            assertEquals(0L, track.first().jsonObject.getValue("t").jsonPrimitive.content.toLong())
        }
    }

    // 10. Unknown upstream account/PII fields are never parsed into models and never show up in toString().
    @Test
    fun `unused sensitive fields never appear in parsed charging models`() = forAll(arbSentinel) { sentinel ->
        val outletRaw = buildJsonObject {
            put("code", "1")
            put("data", buildJsonObject {
                put("outlet", buildJsonObject {
                    put("vOutletNo", "OUTLET-1")
                    put("vOutletName", "1号插座")
                    put("iCurrentChargingRecordId", 1588565802L)
                    put("iState", 1)
                    put("userName", sentinel)
                    put("userPhone", sentinel)
                    put("idCard", sentinel)
                })
                put("station", buildJsonObject {
                    put("iHardWareState", "在线")
                    put("ownerPhone", sentinel)
                })
                put("userAccountBalance", sentinel)
                put("wxaOpenId", sentinel)
                put("token", sentinel)
                put("password", sentinel)
                put("nickName", sentinel)
                put("usedmin", 10)
                put("usedfee", 1.23)
                put("currentUser", true)
            })
        }.toString()
        val status = ChargingParser.parseOutletStatus(
            outletRaw,
            ChargingOutlet(outletNo = "OUTLET-1", serialNo = 1, name = "1号插座"),
        )
        assertFalse("outlet model leaked unknown field: $status", status.toString().contains(sentinel))

        val nearbyRaw = buildJsonObject {
            put("code", "1")
            put("data", buildJsonObject {
                put("totalRows", 1)
                put("elecStationData", buildJsonArray {
                    add(buildJsonObject {
                        put("stationId", 42)
                        put("stationName", "站点")
                        put("ownerPhone", sentinel)
                        put("contact", sentinel)
                        put("distance", 10)
                    })
                })
            })
        }.toString()
        val page = ChargingParser.parseNearby(nearbyRaw)
        assertFalse("nearby model leaked unknown field: $page", page.toString().contains(sentinel))

        val accountRaw = buildJsonObject {
            put("code", "1")
            put("data", buildJsonObject {
                put("userMobile", "13800138000")
                put("funds", 1.0)
                put("couponFunds", 2.0)
                put("wxaOpenId", sentinel)
                put("sessionKey", sentinel)
                put("token", sentinel)
                put("password", sentinel)
            })
        }.toString()
        val account = ChargingParser.parseAccount(accountRaw)
        assertFalse("account model leaked unknown field: $account", account.toString().contains(sentinel))
    }

    // 11. Mobile masking and money formatting are exact and never reveal the middle digits.
    @Test
    fun `mobile masking hides middle digits and money formatting is exact`() = forAll(
        arbIdentityText,
        arbMoneyCents,
    ) { rawMobile, cents ->
        val trimmed = rawMobile.trim()
        val expectedMask = when {
            trimmed.length == 11 -> trimmed.take(3) + "****" + trimmed.takeLast(4)
            trimmed.length >= 4 -> "尾号 " + trimmed.takeLast(4)
            else -> "已登录"
        }
        assertEquals(expectedMask, maskChargingMobile(rawMobile))
        if (trimmed.length == 11) {
            // The full phone number must never survive masking.
            assertFalse(maskChargingMobile(rawMobile).contains(trimmed))
        }
        val expectedMoney = "${cents / 100}.${(cents % 100).toString().padStart(2, '0')}"
        assertEquals(expectedMoney, formatChargingMoney(cents / 100.0))
    }

    // 12. Captcha refresh is offered exactly while manual verification is missing/retryable or ticket-bearing SMS failed.
    @Test
    fun `captcha refresh policy only offers recovery in non-verified states`() = forAll(Arb.int(0, 31)) { bits ->
        val state = ChargingLoginState(
            captchaLoading = (bits and 1) != 0,
            sliderVerifying = (bits and 2) != 0,
            sliderVerified = (bits and 4) != 0,
            sliderToken = if ((bits and 8) != 0) "retained-token" else null,
            smsError = if ((bits and 16) != 0) "短信请求失败" else null,
        )
        val expected = !state.captchaLoading && !state.sliderVerifying &&
            ((state.sliderToken == null && !state.sliderVerified) ||
                (state.sliderToken != null && state.smsError != null))
        assertEquals(expected, canRefreshChargingCaptcha(state))
    }

    // 13. Successful SMS send consumes the one-shot ticket but keeps the verified UI and never auto-refreshes captcha.
    @Test
    fun `sms success consumes ticket but keeps slider verified without refreshing captcha`() = forAll(
        arbValidMobile,
        arbToken,
        arbServiceMessage,
    ) { mobile, sliderToken, smsMessage ->
        val gateway = FakeChargingGateway().apply {
            sliderTokenResult = sliderToken
            smsResult = smsMessage
        }
        val viewModel = ChargingViewModel(gateway, FakeChargingLocationSource())
        settle()
        viewModel.openLogin()
        settle()
        val captcha = requireNotNull(viewModel.state.value.login.captcha)
        viewModel.verifySlider(sampleAnswer(captcha))
        settle()
        assertEquals(sliderToken, viewModel.state.value.login.sliderToken)

        viewModel.requestSmsCode("  $mobile  ")
        runCurrent()

        val justSent = viewModel.state.value.login
        assertEquals(listOf(mobile to sliderToken), gateway.smsCalls)
        assertTrue(justSent.sliderVerified)
        assertNull(justSent.sliderToken)
        assertNull(justSent.captcha)
        assertFalse(justSent.captchaLoading)
        assertFalse(justSent.sendingSms)
        assertEquals(smsMessage, justSent.smsMessage)
        assertNull(justSent.smsError)
        assertEquals(ChargingViewModel.SMS_COOLDOWN_SECONDS, justSent.smsCooldownSeconds)
        assertFalse(canRefreshChargingCaptcha(justSent))
        assertEquals(1, gateway.captchaCalls)

        // A cooldown tick must not wipe the verified presentation.
        mainDispatcher.scheduler.advanceTimeBy(1_000L)
        runCurrent()
        val ticking = viewModel.state.value.login
        assertTrue(ticking.sliderVerified)
        assertNull(ticking.captcha)
        assertEquals(smsMessage, ticking.smsMessage)
        assertEquals(ChargingViewModel.SMS_COOLDOWN_SECONDS - 1, ticking.smsCooldownSeconds)
        assertEquals(1, gateway.captchaCalls)

        settle()
        val afterCooldown = viewModel.state.value.login
        assertEquals(0, afterCooldown.smsCooldownSeconds)
        assertTrue(afterCooldown.sliderVerified)
        assertNull(afterCooldown.captcha)
        assertEquals(smsMessage, afterCooldown.smsMessage)
        assertEquals(1, gateway.captchaCalls)
        assertEquals(1, gateway.smsCalls.size)
    }

    // 14. Failed SMS keeps the one-shot ticket for user-controlled retry and never swaps the captcha automatically.
    @Test
    fun `sms failure retains ticket and only explicit refresh clears it`() = forAll(
        arbValidMobile,
        arbToken,
        arbRawString,
    ) { mobile, sliderToken, rawMessage ->
        val failureMessage = "SMS失败:$rawMessage"
        val gateway = FakeChargingGateway().apply {
            sliderTokenResult = sliderToken
            smsFailure = ChargingException(failureMessage)
        }
        val viewModel = ChargingViewModel(gateway, FakeChargingLocationSource())
        settle()
        viewModel.openLogin()
        settle()
        val firstCaptcha = requireNotNull(viewModel.state.value.login.captcha)
        viewModel.verifySlider(sampleAnswer(firstCaptcha))
        settle()
        viewModel.requestSmsCode(mobile)
        runCurrent()

        val failed = viewModel.state.value.login
        assertEquals(failureMessage, failed.smsError)
        assertTrue(failed.sliderVerified)
        assertEquals(sliderToken, failed.sliderToken)
        assertNull(failed.smsMessage)
        // A failed send keeps the already-verified captcha in place; only an explicit refresh replaces it.
        assertEquals(firstCaptcha, failed.captcha)
        assertFalse(failed.sendingSms)
        assertEquals(0, failed.smsCooldownSeconds)
        assertEquals(1, gateway.captchaCalls)
        assertTrue(canRefreshChargingCaptcha(failed))

        viewModel.refreshCaptcha()
        settle()
        val refreshed = viewModel.state.value.login
        assertNull(refreshed.sliderToken)
        assertFalse(refreshed.sliderVerified)
        assertNull(refreshed.smsError)
        assertFalse(refreshed.captchaLoading)
        assertEquals(2, gateway.captchaCalls)
        assertNotNull(refreshed.captcha)
        assertFalse(refreshed.captcha!!.id == firstCaptcha.id)
    }

    // 15. loginWithSms trims and calls the gateway exactly once iff mobile and code are valid.
    @Test
    fun `login normalizes input and only calls gateway for valid credentials`() = forAll(
        arbMobileInput,
        arbCodeInput,
    ) { mobile, code ->
        val gateway = FakeChargingGateway().apply {
            session = false
            loginResult = ChargingAccount(mobile = null, balanceYuan = 1.0, couponBalanceYuan = 2.0)
            accountResult = ChargingAccount(mobile = null, balanceYuan = 1.0, couponBalanceYuan = 2.0)
        }
        val viewModel = ChargingViewModel(gateway, FakeChargingLocationSource())
        settle()
        viewModel.loginWithSms(mobile, code)
        settle()

        val normalizedMobile = mobile.trim()
        val normalizedCode = code.trim()
        val validMobile = normalizedMobile.matches(Regex("^1\\d{10}$"))
        val state = viewModel.state.value
        when {
            !validMobile -> {
                assertTrue("invalid mobile must not reach gateway", gateway.loginCalls.isEmpty())
                assertEquals("请输入正确的 11 位手机号", state.login.loginError)
                assertFalse(state.loggedIn)
                assertNull(state.accountMobile)
            }

            !normalizedCode.isNotBlank() -> {
                assertTrue("blank code must not reach gateway", gateway.loginCalls.isEmpty())
                assertEquals("请输入短信验证码", state.login.loginError)
                assertFalse(state.loggedIn)
                assertNull(state.accountMobile)
            }

            else -> {
                assertEquals(listOf(normalizedMobile to normalizedCode), gateway.loginCalls)
                assertTrue(state.loggedIn)
                assertEquals(normalizedMobile, state.accountMobile)
                assertNull(state.login.loginError)
                assertEquals(1, gateway.accountCalls)
            }
        }
    }

    // 16. Start write is page-level single-flight, blocks stop/re-entry/sheet switch while busy, and never auto-retries.
    @Test
    fun `start charging is single flight across sheet close and failed writes are not retried`() = forAll(
        arbOutletNo,
        arbOperationPlan,
        arbRawString,
        arbMessageOrEmpty,
    ) { outletNo, plan, failureMessage, resultMessage ->
        val station = ChargingStation(id = 1L, name = "吉职校园充电站", locationWgs84 = GeoPoint(27.09, 114.91))
        val otherStation = ChargingStation(id = 2L, name = "另一充电站")
        val outlet = sampleOutlet(outletNo = outletNo)
        val ownCharging = sampleOutlet(
            outletNo = "STOP-1",
            availability = OutletAvailability.OCCUPIED,
            recordId = 999L,
            isCurrentUserCharging = true,
        )
        val expectedReason = reasonOf(failureMessage)
        val gateway = FakeChargingGateway().apply {
            session = true
            savedMobileValue = "13800138000"
            nearbyResult = ChargingNearbyPage(1, listOf(station))
            accountResult = ChargingAccount("13800138000", 10.15)
            outletResponses[1L] = listOf(outlet)
            startResult = ChargingActionResult(resultMessage, 188L)
            if (!plan.succeed) {
                startFailure = ChargingException(failureMessage, authExpired = plan.authExpired)
            }
        }
        val viewModel = ChargingViewModel(gateway, FakeChargingLocationSource())
        settle()
        viewModel.openStation(station)
        settle()

        val gate = CompletableDeferred<Unit>()
        gateway.startGate = gate
        viewModel.startCharging(outlet)
        runCurrent()
        assertEquals(listOf(outlet), gateway.startCalls)
        assertTrue(viewModel.state.value.actionBusy)
        assertEquals(outletNo, viewModel.state.value.startingOutletNo)

        repeat(plan.extraAttempts) {
            viewModel.startCharging(outlet)
            viewModel.stopCharging(ownCharging)
            if (plan.closeSheet) viewModel.closeStation()
            viewModel.openStation(otherStation)
            runCurrent()
        }
        assertEquals("duplicate or retried start must never reach gateway", 1, gateway.startCalls.size)
        assertTrue(gateway.stopCalls.isEmpty())
        val whileBusy = viewModel.state.value
        assertTrue(whileBusy.actionBusy)
        assertEquals(outletNo, whileBusy.startingOutletNo)
        assertNull(whileBusy.stoppingRecordId)
        if (plan.closeSheet) {
            assertNull(whileBusy.selectedStation)
        } else {
            assertEquals(station.id, whileBusy.selectedStation?.id)
        }

        gate.complete(Unit)
        settle()
        assertEquals(1, gateway.startCalls.size)
        assertTrue(gateway.stopCalls.isEmpty())
        val finished = viewModel.state.value
        assertFalse(finished.actionBusy)
        assertNull(finished.startingOutletNo)
        assertNull(finished.stoppingRecordId)
        when {
            plan.succeed -> {
                assertEquals(resultMessage.ifBlank { START_FALLBACK_MESSAGE }, finished.actionMessage)
                assertNull(finished.actionError)
                assertTrue(finished.loggedIn)
                assertEquals(0, gateway.clearSessionCalls)
            }

            plan.authExpired -> {
                assertNull(finished.actionMessage)
                assertNull(finished.actionError)
                assertFalse(finished.loggedIn)
                assertNull(finished.accountMobile)
                assertNull(finished.accountBalanceYuan)
                assertTrue(finished.login.visible)
                assertEquals(expectedReason, finished.login.notice)
                assertEquals(1, gateway.clearSessionCalls)
                assertFalse(gateway.session)
            }

            else -> {
                assertNull(finished.actionMessage)
                assertEquals(expectedReason, finished.actionError)
                assertTrue(finished.loggedIn)
                assertEquals(0, gateway.clearSessionCalls)
            }
        }
    }

    // 17. Stop write shares the same page-level single-flight and never auto-retries a failure.
    @Test
    fun `stop charging is single flight and failed writes are not retried`() = forAll(
        arbPositiveRecordId,
        arbOperationPlan,
        arbRawString,
        arbMessageOrEmpty,
    ) { recordId, plan, failureMessage, resultMessage ->
        val station = ChargingStation(id = 1L, name = "吉职校园充电站")
        val otherStation = ChargingStation(id = 2L, name = "另一充电站")
        val chargingOutlet = sampleOutlet(
            outletNo = "STOP-1",
            availability = OutletAvailability.OCCUPIED,
            recordId = recordId,
            isCurrentUserCharging = true,
        )
        val availableOutlet = sampleOutlet(outletNo = "START-1")
        val expectedReason = reasonOf(failureMessage)
        val gateway = FakeChargingGateway().apply {
            session = true
            savedMobileValue = "13800138000"
            nearbyResult = ChargingNearbyPage(1, listOf(station))
            accountResult = ChargingAccount("13800138000", 10.15)
            outletResponses[1L] = listOf(chargingOutlet, availableOutlet)
            stopResult = ChargingActionResult(resultMessage, recordId)
            if (!plan.succeed) {
                stopFailure = ChargingException(failureMessage, authExpired = plan.authExpired)
            }
        }
        val viewModel = ChargingViewModel(gateway, FakeChargingLocationSource())
        settle()
        viewModel.openStation(station)
        settle()

        val gate = CompletableDeferred<Unit>()
        gateway.stopGate = gate
        viewModel.stopCharging(chargingOutlet)
        runCurrent()
        assertEquals(listOf(recordId), gateway.stopCalls)
        assertTrue(viewModel.state.value.actionBusy)
        assertEquals(recordId, viewModel.state.value.stoppingRecordId)

        repeat(plan.extraAttempts) {
            viewModel.stopCharging(chargingOutlet)
            viewModel.startCharging(availableOutlet)
            if (plan.closeSheet) viewModel.closeStation()
            viewModel.openStation(otherStation)
            runCurrent()
        }
        assertEquals("duplicate or retried stop must never reach gateway", 1, gateway.stopCalls.size)
        assertTrue(gateway.startCalls.isEmpty())
        val whileBusy = viewModel.state.value
        assertTrue(whileBusy.actionBusy)
        assertEquals(recordId, whileBusy.stoppingRecordId)
        assertNull(whileBusy.startingOutletNo)
        if (plan.closeSheet) {
            assertNull(whileBusy.selectedStation)
        } else {
            assertEquals(station.id, whileBusy.selectedStation?.id)
        }

        gate.complete(Unit)
        settle()
        assertEquals(1, gateway.stopCalls.size)
        assertTrue(gateway.startCalls.isEmpty())
        val finished = viewModel.state.value
        assertFalse(finished.actionBusy)
        assertNull(finished.stoppingRecordId)
        assertNull(finished.startingOutletNo)
        when {
            plan.succeed -> {
                assertEquals(resultMessage.ifBlank { STOP_FALLBACK_MESSAGE }, finished.actionMessage)
                assertNull(finished.actionError)
                assertTrue(finished.loggedIn)
                assertEquals(0, gateway.clearSessionCalls)
            }

            plan.authExpired -> {
                assertNull(finished.actionMessage)
                assertNull(finished.actionError)
                assertFalse(finished.loggedIn)
                assertNull(finished.accountMobile)
                assertTrue(finished.login.visible)
                assertEquals(expectedReason, finished.login.notice)
                assertEquals(1, gateway.clearSessionCalls)
            }

            else -> {
                assertNull(finished.actionMessage)
                assertEquals(expectedReason, finished.actionError)
                assertTrue(finished.loggedIn)
                assertEquals(0, gateway.clearSessionCalls)
            }
        }
    }

    // 18. UNKNOWN/OCCUPIED outlets and foreign/missing-record orders never reach the official write endpoints.
    @Test
    fun `start and stop guards block unsafe writes for arbitrary outlet statuses`() = forAll(
        Arb.int(0, 2),
        Arb.int(0, 3),
        Arb.boolean(),
    ) { availabilityIndex, recordKind, currentUser ->
        val availability = OutletAvailability.values()[availabilityIndex]
        val recordId: Long? = when (recordKind) {
            0 -> null
            1 -> 0L
            2 -> -5L
            else -> 188L
        }
        val outlet = sampleOutlet(
            outletNo = "GUARD-1",
            availability = availability,
            recordId = recordId,
            isCurrentUserCharging = currentUser,
        )
        val station = ChargingStation(id = 1L, name = "站点")
        val gateway = FakeChargingGateway().apply {
            session = true
            savedMobileValue = "13800138000"
            nearbyResult = ChargingNearbyPage(1, listOf(station))
            accountResult = ChargingAccount("13800138000", 1.0)
            outletResponses[1L] = listOf(outlet)
        }
        val viewModel = ChargingViewModel(gateway, FakeChargingLocationSource())
        settle()
        viewModel.openStation(station)
        settle()
        val shown = viewModel.state.value.outlets.single()

        viewModel.startCharging(shown)
        settle()
        val startAllowed = availability == OutletAvailability.AVAILABLE && recordId == null
        if (startAllowed) {
            assertEquals(listOf(shown), gateway.startCalls)
            assertTrue(viewModel.state.value.actionError == null)
            assertTrue(viewModel.state.value.actionLocked)
        } else {
            assertTrue("non-available outlet must not be started", gateway.startCalls.isEmpty())
            assertEquals("该插座当前不是空闲可用状态，请刷新后重试", viewModel.state.value.actionError)
            assertNull(viewModel.state.value.startingOutletNo)
        }

        viewModel.stopCharging(shown)
        settle()
        val stopAllowed = availability == OutletAvailability.OCCUPIED &&
            currentUser && recordId != null && recordId > 0L
        if (startAllowed) {
            // 受理的启动结果尚未被新状态确认，写锁必须阻止随后停止。
            assertTrue("pending start must block stop", gateway.stopCalls.isEmpty())
        } else if (stopAllowed) {
            assertEquals(listOf(recordId), gateway.stopCalls)
            assertNull(viewModel.state.value.actionError)
        } else {
            assertTrue("foreign or invalid order must not be stopped", gateway.stopCalls.isEmpty())
            assertEquals("未确认这是当前账号的充电订单，请刷新插座状态后再试", viewModel.state.value.actionError)
            assertNull(viewModel.state.value.stoppingRecordId)
        }
    }

    // 19. Late outlet responses from an older station generation, or after close, never overwrite the view.
    @Test
    fun `late outlet responses from older generations or after close are discarded`() = forAll(
        Arb.long(1L, 100_000L),
        Arb.long(1L, 10_000L),
        Arb.list(Arb.int(1, 999), 1..3),
        Arb.list(Arb.int(1, 999), 1..3),
    ) { baseId, delta, serialsA, serialsB ->
        val idA = baseId
        val idB = baseId + delta
        val stationA = ChargingStation(id = idA, name = "A站")
        val stationB = ChargingStation(id = idB, name = "B站")
        val outletsA = serialsA.mapIndexed { index, serial ->
            sampleOutlet(
                outletNo = "A-$idA-$index-$serial",
                serialNo = serial,
                availability = if (index % 2 == 0) OutletAvailability.AVAILABLE else OutletAvailability.OCCUPIED,
                recordId = if (index % 2 == 0) null else idA + index + 1,
            )
        }
        val outletsB = serialsB.mapIndexed { index, serial ->
            sampleOutlet(
                outletNo = "B-$idB-$index-$serial",
                serialNo = serial,
                availability = OutletAvailability.OCCUPIED,
                recordId = idB + index + 1,
            )
        }
        val gateA = CompletableDeferred<Unit>()
        val gateB = CompletableDeferred<Unit>()
        val gateway = FakeChargingGateway().apply {
            session = true
            savedMobileValue = "13800138000"
            nearbyResult = ChargingNearbyPage(2, listOf(stationA, stationB))
            accountResult = ChargingAccount("13800138000", 1.0)
            outletResponses[idA] = outletsA
            outletResponses[idB] = outletsB
            outletGates[idA] = gateA
            outletGates[idB] = gateB
        }
        val viewModel = ChargingViewModel(gateway, FakeChargingLocationSource())
        settle()
        assertTrue(gateway.outletCalls.isEmpty())

        viewModel.openStation(stationA)
        runCurrent()
        assertEquals(stationA, viewModel.state.value.selectedStation)
        assertTrue(viewModel.state.value.outletsLoading)
        assertTrue(viewModel.state.value.outlets.isEmpty())

        viewModel.openStation(stationB)
        runCurrent()
        assertEquals(stationB, viewModel.state.value.selectedStation)
        assertEquals(listOf(idA, idB), gateway.outletCalls.toList())

        gateB.complete(Unit)
        settle()
        assertEquals(stationB, viewModel.state.value.selectedStation)
        assertEquals(outletsB, viewModel.state.value.outlets)
        assertFalse(viewModel.state.value.outletsLoading)

        // The stale A response lands after B was already rendered.
        gateA.complete(Unit)
        settle()
        assertEquals(stationB, viewModel.state.value.selectedStation)
        assertEquals("stale station A response must not overwrite B", outletsB, viewModel.state.value.outlets)
        assertFalse(viewModel.state.value.outletsLoading)
        assertFalse(viewModel.state.value.outletsRefreshing)

        // Closing the sheet also invalidates its in-flight request.
        val closeGate = CompletableDeferred<Unit>()
        gateway.outletGates[idA] = closeGate
        viewModel.openStation(stationA)
        runCurrent()
        assertEquals(stationA, viewModel.state.value.selectedStation)
        viewModel.closeStation()
        closeGate.complete(Unit)
        settle()
        val closed = viewModel.state.value
        assertNull(closed.selectedStation)
        assertTrue(closed.outlets.isEmpty())
        assertFalse(closed.outletsLoading)
        assertFalse(closed.outletsRefreshing)
        assertNull(closed.outletsError)
        assertNull(closed.outletsUpdatedAt)
    }

    // 20. Logout clears account UI immediately and a late old-account balance response cannot resurrect it.
    @Test
    fun `logout clears account and late balance response cannot resurrect the session`() = forAll(
        arbValidMobile,
        arbMoneyCents,
        arbMoneyCents,
    ) { oldMobile, balanceCents, couponCents ->
        val gate = CompletableDeferred<Unit>()
        val gateway = FakeChargingGateway().apply {
            session = true
            savedMobileValue = oldMobile
            nearbyResult = ChargingNearbyPage(0, emptyList())
            accountGate = gate
            accountResult = ChargingAccount(
                mobile = oldMobile,
                balanceYuan = balanceCents / 100.0,
                couponBalanceYuan = couponCents / 100.0,
            )
        }
        val viewModel = ChargingViewModel(gateway, FakeChargingLocationSource())
        runCurrent()
        assertEquals(1, gateway.accountCalls)
        assertTrue(viewModel.state.value.loggedIn)
        assertEquals(oldMobile, viewModel.state.value.accountMobile)
        assertTrue(viewModel.state.value.accountLoading)

        viewModel.logout()
        val loggedOut = viewModel.state.value
        assertEquals(1, gateway.clearSessionCalls)
        assertFalse(gateway.session)
        assertNull(gateway.savedMobileValue)
        assertFalse(loggedOut.loggedIn)
        assertNull(loggedOut.accountMobile)
        assertNull(loggedOut.accountBalanceYuan)
        assertNull(loggedOut.accountCouponBalanceYuan)
        assertFalse(loggedOut.accountLoading)
        assertNull(loggedOut.accountError)
        assertNull(loggedOut.accountUpdatedAt)

        gate.complete(Unit)
        settle()
        val afterLateResponse = viewModel.state.value
        assertEquals(1, gateway.accountCalls)
        assertEquals(1, gateway.clearSessionCalls)
        assertFalse(afterLateResponse.loggedIn)
        assertNull(afterLateResponse.accountMobile)
        assertNull(afterLateResponse.accountBalanceYuan)
        assertNull(afterLateResponse.accountCouponBalanceYuan)
        assertFalse(afterLateResponse.accountLoading)
        assertNull(afterLateResponse.accountError)
        assertNull(afterLateResponse.accountUpdatedAt)
    }

    // 21. Atomic conditional secret writes let only the current token commit; logout erases only charging secrets.
    @Test
    fun `stale token cannot overwrite new account secrets after switch or logout`() = forAll(
        arbTokenPair,
        arbNonBlankMobileLike,
        arbNonBlankMobileLike,
        arbPositiveRecordId,
    ) { tokens, oldMobile, newMobile, recordId ->
        val (oldToken, newToken) = tokens
        assertTrue(oldToken != newToken)
        val store = TokenStore(InMemorySharedPreferences())
        store.putSecret("unrelated_campus_secret", "keep-me")
        store.putSecret(TokenStore.CHARGING_TOKEN_KEY, oldToken)
        store.putSecret(MOBILE_KEY, oldMobile)
        store.putSecret(RECORD_KEY, "111")

        // Switch to a new account while old responses are still in flight.
        store.putSecret(TokenStore.CHARGING_TOKEN_KEY, newToken)
        store.putSecret(MOBILE_KEY, newMobile)
        assertFalse(store.commitSecretIfToken(oldToken, MOBILE_KEY, oldMobile))
        assertFalse(store.commitSecretIfToken(oldToken, RECORD_KEY, recordId.toString()))
        assertEquals(newMobile, store.getSecret(MOBILE_KEY))
        assertEquals("111", store.getSecret(RECORD_KEY))

        // The matching current token is allowed to commit.
        assertTrue(store.commitSecretIfToken(newToken, RECORD_KEY, recordId.toString()))
        assertEquals(recordId.toString(), store.getSecret(RECORD_KEY))

        val repository = ChargingRepository(store, idleClient, chargingBaseUrl)
        assertTrue(repository.hasSession())
        assertEquals(newMobile, repository.savedMobile())
        repository.clearSession()
        assertFalse(repository.hasSession())
        assertNull(repository.savedMobile())
        assertNull(store.getSecret(TokenStore.CHARGING_TOKEN_KEY))
        assertNull(store.getSecret(RECORD_KEY))
        assertEquals("keep-me", store.getSecret("unrelated_campus_secret"))

        // Neither old nor logged-out token can resurrect the record after clearSession().
        assertFalse(store.commitSecretIfToken(oldToken, RECORD_KEY, recordId.toString()))
        assertFalse(store.commitSecretIfToken(newToken, RECORD_KEY, recordId.toString()))
        assertNull(store.getSecret(RECORD_KEY))
    }

    // 22. Repository start: unsafe/missing-plan outlets send zero requests; valid ones send exactly one guarded body.
    @Test
    fun `repository start guards unsafe outlets and sends one guarded request otherwise`() = forAll(
        arbRepositoryOutletCase,
    ) { case ->
        resetSyntheticTransport()
        enqueueSynthetic(
            200,
            """{"code":"1","success":true,"data":{"recordId":456,"state":true,"message":"启动成功"}}""",
        )
        val (repository, store) = repositoryFor()
        val outlet = ChargingOutletStatus(
            outletNo = "OUTLET-PROP",
            serialNo = 1,
            name = "01号插座",
            availability = case.availability,
            hardwareOnline = true,
            billingType = case.billingType,
            stationBillingTypeId = case.planId,
            safeOpenFlag = case.safeFlag,
        )
        val shouldSend = case.availability == OutletAvailability.AVAILABLE &&
            case.billingType != null && case.planId != null
        if (shouldSend) {
            val result = runBlocking { repository.startCharging(outlet, null, case.requestedSafe) }
            assertEquals("启动成功", result.message)
            assertEquals(456L, result.recordId)
            assertEquals(1, syntheticCallCount.get())
            assertEquals("property-token-123", store.getSecret(TokenStore.CHARGING_TOKEN_KEY))
            assertEquals("456", store.getSecret(RECORD_KEY))
            val sent = Json.parseToJsonElement(requireNotNull(syntheticLastBody)).jsonObject
            assertEquals(case.billingType, sent.getValue("billingType").jsonPrimitive.content.toInt())
            assertEquals("OUTLET-PROP", sent.getValue("outletNo").jsonPrimitive.content)
            val expectedSafe = if (case.requestedSafe != 0 && (case.safeFlag ?: 0) > 0) 1 else 0
            assertEquals(expectedSafe, sent.getValue("safeOpenFlag").jsonPrimitive.content.toInt())
            assertEquals(0, sent.getValue("couponId").jsonPrimitive.content.toInt())
            assertEquals(0, sent.getValue("chargingLength").jsonPrimitive.content.toInt())
            assertEquals(0, sent.getValue("chargingAmount").jsonPrimitive.content.toInt())
            assertEquals(case.planId, sent.getValue("stationBillingTypeId").jsonPrimitive.content.toLong())
        } else {
            val error = expectChargingFailure {
                runBlocking { repository.startCharging(outlet, null, case.requestedSafe) }
            }
            assertNotNull(error.message)
            assertFalse(error.authExpired)
            assertEquals("unsafe start must not touch transport", 0, syntheticCallCount.get())
            assertEquals("111", store.getSecret(RECORD_KEY))
            assertEquals("13800138000", repository.savedMobile())
            assertEquals("property-token-123", store.getSecret(TokenStore.CHARGING_TOKEN_KEY))
        }
    }

    // 23. Repository start failure is attempted exactly once and never retried or persisted.
    @Test
    fun `repository start failure is attempted once and never persisted`() = forAll(
        arbServiceMessage,
        Arb.int(0, 2),
    ) { message, mode ->
        resetSyntheticTransport()
        when (mode) {
            0 -> enqueueSynthetic(
                200,
                buildJsonObject {
                    put("code", "-1")
                    put("msg", message)
                }.toString(),
            )

            1 -> enqueueSynthetic(
                200,
                buildJsonObject {
                    put("code", "1")
                    put("success", true)
                    put("msg", "OK")
                    put("data", buildJsonObject {
                        put("state", false)
                        put("recordId", 999)
                        put("message", message)
                    })
                }.toString(),
            )

            else -> enqueueSynthetic(500, "")
        }
        val (repository, store) = repositoryFor()
        val error = expectChargingFailure {
            runBlocking { repository.startCharging(sampleOutlet(outletNo = "OUTLET-FAIL"), null, 0) }
        }
        assertEquals("failed write must be attempted exactly once", 1, syntheticCallCount.get())
        assertEquals("111", store.getSecret(RECORD_KEY))
        assertEquals("property-token-123", store.getSecret(TokenStore.CHARGING_TOKEN_KEY))
        assertEquals("13800138000", repository.savedMobile())
        assertEquals(
            when (mode) {
                0, 1 -> message.trim()
                else -> "闪开充电服务暂时不可用，请稍后重试"
            },
            error.message,
        )
    }

    // 24. Repository stop validates record ids before transport and never retries a failed stop.
    @Test
    fun `repository stop guards record id and failed stop is attempted once`() = forAll(
        Arb.long(-10L, 20L),
        Arb.int(0, 2),
    ) { recordId, mode ->
        resetSyntheticTransport()
        when (mode) {
            0 -> enqueueSynthetic(200, """{"code":"1","data":"停止成功"}""")
            1 -> enqueueSynthetic(200, """{"code":"-1","msg":"停止失败"}""")
            else -> enqueueSynthetic(500, "")
        }
        val (repository, store) = repositoryFor()
        if (recordId <= 0L) {
            val error = expectChargingFailure { runBlocking { repository.stopCharging(recordId) } }
            assertEquals("缺少有效充电订单，请刷新插座状态", error.message)
            assertEquals(0, syntheticCallCount.get())
            assertEquals("111", store.getSecret(RECORD_KEY))
        } else if (mode == 0) {
            val result = runBlocking { repository.stopCharging(recordId) }
            assertEquals("停止成功", result.message)
            assertEquals(recordId, result.recordId)
            assertEquals(1, syntheticCallCount.get())
            assertNull(store.getSecret(RECORD_KEY))
            assertEquals(recordId, Json.parseToJsonElement(requireNotNull(syntheticLastBody)).jsonObject
                .getValue("recordId").jsonPrimitive.content.toLong())
        } else {
            val error = expectChargingFailure { runBlocking { repository.stopCharging(recordId) } }
            assertNotNull(error.message)
            assertEquals("failed stop must be attempted exactly once", 1, syntheticCallCount.get())
            assertEquals("111", store.getSecret(RECORD_KEY))
            assertEquals("property-token-123", store.getSecret(TokenStore.CHARGING_TOKEN_KEY))
        }
    }
}
