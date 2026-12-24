package com.japt.pocket.v2.data.charging

import com.japt.pocket.v2.domain.charging.ChargingActionResult
import com.japt.pocket.v2.domain.charging.ChargingOutlet
import com.japt.pocket.v2.domain.charging.ChargingSliderAnswer
import com.japt.pocket.v2.domain.charging.ChargingSliderCaptcha
import com.japt.pocket.v2.domain.charging.ChargingSliderPoint
import com.japt.pocket.v2.domain.charging.GeoPoint
import com.japt.pocket.v2.domain.charging.OutletAvailability

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChargingParserTest {

    @Test
    fun parseNearby_readsLiveStationShapeAndConvertsCoordinates() {
        val raw = """
            {"code":1,"msg":"success","success":true,"data":{"totalRows":31,"elecStationData":[
              {"stationId":187982,"stationName":"吉安职院教职工宿舍2","stationNo":"S23072632de4e1c3","switchType":10,"freeNum":8,"distance":499,"latitude":27.09239047948917,"longitude":114.91876532809864,"address":"吉安市吉州区教师公寓(吉安职院)"},
              {"stationId":"144005","stationName":"吉安职院行政楼1","freeNum":"5","distance":"1.2km","latitude":"27.098","longitude":"114.920","address":"校内"},
              {"stationId":187982,"stationName":"重复站点应被丢弃","freeNum":0},
              {"stationId":null,"stationName":"缺少编号"},
              {"stationId":99,"stationName":"坐标非法","latitude":999,"longitude":114.9}
            ]}}
        """.trimIndent()

        val page = ChargingParser.parseNearby(raw)

        assertEquals(31, page.total)
        assertEquals(3, page.stations.size)
        val first = page.stations.first()
        assertEquals(187982L, first.id)
        assertEquals("吉安职院教职工宿舍2", first.name)
        assertEquals("S23072632de4e1c3", first.code)
        assertEquals(8, first.freeCount)
        assertEquals(499, first.distanceMeters)
        assertEquals(10, first.switchType)
        assertEquals("吉安市吉州区教师公寓(吉安职院)", first.address)
        // API 返回 GCJ-02；用于 Android 定位/导航的坐标应转换回 WGS-84，且位于吉安校园附近。
        val point = requireNotNull(first.locationWgs84)
        assertTrue(point.latitude in 27.08..27.11)
        assertTrue(point.longitude in 114.90..114.93)
        assertFalse(point.latitude == 27.09239047948917 && point.longitude == 114.91876532809864)
        assertEquals(5, page.stations[1].freeCount)
        assertNull("非数字距离不应导致整页失败", page.stations[1].distanceMeters)
        assertNull("非法纬度不应生成错误导航点", page.stations.last().locationWgs84)
    }

    @Test
    fun parseNearby_rejectsBusinessErrorsAndMalformedJson() {
        assertThrows(ChargingPayloadException::class.java) {
            ChargingParser.parseNearby("""{"code":-1,"msg":"系统繁忙","data":null}""")
        }
        assertThrows(ChargingPayloadException::class.java) {
            ChargingParser.parseNearby("""{"code":1,"success":false,"msg":"服务暂不可用"}""")
        }
        assertThrows(ChargingPayloadException::class.java) {
            ChargingParser.parseNearby("<html>502 Bad Gateway</html>")
        }
        val empty = ChargingParser.parseNearby("""{"code":1,"data":{"totalRows":0,"elecStationData":[]}}""")
        assertEquals(0, empty.total)
        assertTrue(empty.stations.isEmpty())
    }

    @Test
    fun parseStationOutlets_readsOutletNoAndFallsBackToSerialName() {
        val raw = """
            {"code":1,"data":[
              {"stationId":187982,"outletNo":"O2307262906ac06d","outletSerialNo":1,"ownOpen":true},
              {"stationId":187982,"outletNo":"O2307262906b1297","outletSerialNo":6,"vOutletName":"6号插座"},
              {"stationId":187982,"outletNo":"O2307262906ac06d","outletSerialNo":9},
              {"stationId":187982,"outletSerialNo":10}
            ]}
        """.trimIndent()

        val outlets = ChargingParser.parseStationOutlets(raw)

        assertEquals(2, outlets.size)
        assertEquals("O2307262906ac06d", outlets[0].outletNo)
        assertEquals(1, outlets[0].serialNo)
        assertEquals("插座 1", outlets[0].name)
        assertEquals("6号插座", outlets[1].name)
        assertThrows(ChargingPayloadException::class.java) {
            ChargingParser.parseStationOutlets("""{"code":0,"msg":"请求失败"}""")
        }
    }

    @Test
    fun parseOutletStatus_mapsAvailableOccupiedAndUnknownWithoutLeakingAccountFields() {
        val outlet = ChargingOutlet("O2307262906b1297", 6, "6号插座")
        val occupiedRaw = """
            {"code":1,"data":{"outlet":{"vOutletNo":"O2307262906b1297","vOutletName":"6号插座","iCurrentChargingRecordId":1588056757,"iState":1,"userName":"不应读取","userPhone":"x"},"station":{"iHardWareState":"在线"},"usedmin":210,"usedfee":0.91,"powerFee":{"billingPower":"234W","billingFee":"0.30元/小时"},"chargingBeginTime":"2026-12-22 17:55:25","userAccountBalance":8888}}
        """.trimIndent()
        val occupied = ChargingParser.parseOutletStatus(occupiedRaw, outlet)
        assertEquals(OutletAvailability.OCCUPIED, occupied.availability)
        assertEquals(210, occupied.usedMinutes)
        assertEquals(0.91, occupied.usedFeeYuan!!, 0.0001)
        assertEquals("234W", occupied.powerText)
        assertEquals("0.30元/小时", occupied.billingFeeText)
        assertEquals("2026-12-22 17:55:25", occupied.chargingBeginTime)
        assertEquals(true, occupied.hardwareOnline)

        val availableRaw = """
            {"code":1,"data":{"outlet":{"vOutletNo":"O2307262906b1297","iCurrentChargingRecordId":0,"iState":1},"station":{"iHardWareState":"在线"},"usedmin":0,"usedfee":null,"powerFee":null}}
        """.trimIndent()
        val available = ChargingParser.parseOutletStatus(availableRaw, outlet)
        assertEquals(OutletAvailability.AVAILABLE, available.availability)
        assertEquals("6号插座", available.name)
        assertNull(available.powerText)
        assertNull(available.usedFeeYuan)

        val missingRaw = """{"code":1,"data":{"outlet":{"vOutletNo":"O2307262906b1297"},"station":{"iHardWareState":"在线"}}}"""
        assertEquals(OutletAvailability.UNKNOWN, ChargingParser.parseOutletStatus(missingRaw, outlet).availability)

        val offlineRaw = """{"code":1,"data":{"outlet":{"iCurrentChargingRecordId":0,"iState":1},"station":{"iHardWareState":"离线"}}}"""
        assertEquals(OutletAvailability.UNKNOWN, ChargingParser.parseOutletStatus(offlineRaw, outlet).availability)

        val missingSwitchRaw = """{"code":1,"data":{"outlet":{"iCurrentChargingRecordId":0},"station":{"iHardWareState":"在线"}}}"""
        val missingSwitch = ChargingParser.parseOutletStatus(missingSwitchRaw, outlet)
        assertEquals(OutletAvailability.UNKNOWN, missingSwitch.availability)
        assertEquals(true, missingSwitch.hardwareOnline)

        val missingStationRaw = """{"code":1,"data":{"outlet":{"iCurrentChargingRecordId":0,"iState":1}}}"""
        val missingStation = ChargingParser.parseOutletStatus(missingStationRaw, outlet)
        assertEquals(OutletAvailability.UNKNOWN, missingStation.availability)
        assertNull(missingStation.hardwareOnline)

        val malformedSwitchRaw = """{"code":1,"data":{"outlet":{"iCurrentChargingRecordId":0,"iState":"abc"},"station":{"iHardWareState":"在线"}}}"""
        assertEquals(OutletAvailability.UNKNOWN, ChargingParser.parseOutletStatus(malformedSwitchRaw, outlet).availability)

        assertThrows(ChargingPayloadException::class.java) {
            ChargingParser.parseOutletStatus("""{"code":1,"data":null}""", outlet)
        }
    }

    @Test
    fun coordinateConversion_isLocalizedAndReversibleAroundCampus() {
        val campusWgs = GeoPoint(27.0974747, 114.9190854)
        val gcj = ChinaCoordinates.wgs84ToGcj02(campusWgs)
        assertTrue(kotlin.math.abs(gcj.latitude - campusWgs.latitude) in 0.0001..0.01)
        assertTrue(kotlin.math.abs(gcj.longitude - campusWgs.longitude) in 0.0001..0.02)

        val roundTrip = ChinaCoordinates.gcj02ToWgs84(gcj)
        assertEquals(campusWgs.latitude, roundTrip.latitude, 0.0001)
        assertEquals(campusWgs.longitude, roundTrip.longitude, 0.0001)

        val outside = GeoPoint(48.8566, 2.3522)
        assertEquals(outside, ChinaCoordinates.wgs84ToGcj02(outside))
    }

    @Test
    fun parseOutletStatus_readsCapturedBillAndOwnershipFieldsForOfficialWrites() {
        val outlet = ChargingOutlet("O2307262906ac06d", 1, "插座1")
        val available = """
            {"code":"1","success":true,"data":{
              "outlet":{"vOutletNo":"O2307262906ac06d","vOutletName":"插座1","iCurrentChargingRecordId":0,"iState":1},
              "station":{"iHardWareState":"在线"},
              "billListDtoList":[
                {"billingType":2,"stationBillingTypeId":null,"billingTypeName":"按次"},
                {"billingType":1,"stationBillingTypeId":212403,"billingTypeName":"分钟计费","isDefaultBilling":1}
              ],
              "currentUser":null,"safeOpenFlag":1,"closeWuyouSwitch":0,"safeOpenFee":0.09
            }}
        """.trimIndent()
        val parsed = ChargingParser.parseOutletStatus(available, outlet)
        assertEquals(OutletAvailability.AVAILABLE, parsed.availability)
        assertEquals(1, parsed.billingType)
        assertEquals(212403L, parsed.stationBillingTypeId)
        assertEquals(1, parsed.safeOpenFlag)
        assertEquals(0.09, parsed.safeOpenFeeYuan!!, 0.0001)
        assertFalse(parsed.isCurrentUserCharging)
        assertNull(parsed.recordId)

        val occupied = """
            {"code":"1","data":{
              "outlet":{"vOutletNo":"O2307262906ac06d","iCurrentChargingRecordId":1588565802,"iState":1},
              "station":{"iHardWareState":"在线"},"currentUser":true,"usedmin":1,"usedfee":0.0,
              "billListDtoList":[{"billingType":1,"isDefaultBilling":1}]
            }}
        """.trimIndent()
        val charging = ChargingParser.parseOutletStatus(occupied, outlet)
        assertEquals(OutletAvailability.OCCUPIED, charging.availability)
        assertEquals(1588565802L, charging.recordId)
        assertTrue(charging.isCurrentUserCharging)
        assertNull("占用状态的计费方案可能为空，不能凭空补造", charging.stationBillingTypeId)
    }

    @Test
    fun parseLoginFlowResponses_validateTokensAndReturnedAccount() {
        val captcha = ChargingParser.parseSliderCaptcha(
            """{"code":"1","data":{"id":"captcha-1","backgroundImage":"data:image/png;base64,QUFB","templateImage":"QkJC","backgroundImageWidth":320,"backgroundImageHeight":160,"templateImageWidth":54,"templateImageHeight":54}}""",
        )
        assertEquals("captcha-1", captcha.id)
        assertEquals("QUFB", captcha.backgroundBase64)
        assertEquals("QkJC", captcha.templateBase64)
        assertEquals(320, captcha.backgroundWidth)
        assertEquals(54, captcha.templateWidth)
        assertEquals("slider-token-123", ChargingParser.parseSliderToken("""{"code":"1","data":{"token":"slider-token-123"}}"""))
        assertThrows(ChargingPayloadException::class.java) {
            ChargingParser.parseSliderToken("""{"code":"1","data":{"token":"x"}}""")
        }
        assertEquals("验证码发送成功", ChargingParser.parseSmsSentMessage("""{"code":"1","msg":"验证码发送成功"}"""))
        assertEquals("验证码已发送，请留意短信", ChargingParser.parseSmsSentMessage("""{"code":"1","msg":"OK"}"""))
        assertEquals("login-token-12345", ChargingParser.parseLoginToken("""{"code":"1","data":{"token":"login-token-12345","mobile":"13800138000"}}"""))
        assertEquals("13800138000", ChargingParser.parseLoginMobile("""{"code":"1","data":{"token":"login-token-12345","mobile":"13800138000"}}"""))

        val account = ChargingParser.parseAccount("""{"code":"1","data":{"funds":10.15,"userMobile":"13800138000","wxaOpenId":"private"}}""")
        assertEquals("13800138000", account.mobile)
        assertEquals(10.15, account.balanceYuan!!, 0.0001)
        assertNull(account.couponBalanceYuan)
        assertThrows(ChargingPayloadException::class.java) {
            ChargingParser.parseAccount("""{"code":"A0340","msg":"登录已失效","success":false}""")
        }
    }

    @Test
    fun loginResponses_acceptStringifiedEnvelopesAndTopLevelSession() {
        val stringifiedLogin = """{"code":"1","data":"{\"token\":\"login-string-token\",\"mobile\":\"13800138000\"}"}"""
        assertEquals("login-string-token", ChargingParser.parseLoginToken(stringifiedLogin))
        assertEquals("13800138000", ChargingParser.parseLoginMobile(stringifiedLogin))

        val stringifiedAccount = """{"code":"1","data":"{\"funds\":12.5,\"userMobile\":\"13800138000\"}"}"""
        val account = ChargingParser.parseAccount(stringifiedAccount)
        assertEquals("13800138000", account.mobile)
        assertEquals(12.5, account.balanceYuan!!, 0.0001)

        val nestedEnvelope = """{"code":"1","data":{"code":"1","data":{"funds":8.8,"userMobile":"13900000000"}}}"""
        assertEquals(8.8, ChargingParser.parseAccount(nestedEnvelope).balanceYuan!!, 0.0001)

        val topLevel = """{"code":"1","data":null,"token":"top-level-token","mobile":"13900000000","funds":3.5,"userMobile":"13900000000"}"""
        assertEquals("top-level-token", ChargingParser.parseLoginToken(topLevel))
        assertEquals(3.5, ChargingParser.parseAccount(topLevel).balanceYuan!!, 0.0001)

        assertThrows(ChargingPayloadException::class.java) {
            ChargingParser.parseLoginToken("""{"code":"1","data":null,"msg":"OK"}""")
        }
    }

    @Test
    fun accountResponse_keepsRechargeFundsAndCouponFundsSeparate() {
        val raw = """{"code":"1","success":true,"data":{"userMobile":"13800138000","funds":0.0,"couponFunds":2.04,"totalCreditFee":0.0,"point":4616}}"""

        val account = ChargingParser.parseAccount(raw)

        assertEquals(0.0, account.balanceYuan!!, 0.0001)
        assertEquals(2.04, account.couponBalanceYuan!!, 0.0001)
        assertEquals("13800138000", account.mobile)
    }

    @Test
    fun loginResponses_acceptRegistrationSuccessWithSessionTokenAndKeepFailuresVisible() {
        val zeroCodeSuccess = """{"code":0,"success":true,"msg":"注册成功","data":{"token":"fresh-session-token","mobile":"13800138000","registerId":"register-1"}}"""
        assertEquals("fresh-session-token", ChargingParser.parseLoginToken(zeroCodeSuccess))
        assertEquals("13800138000", ChargingParser.parseLoginMobile(zeroCodeSuccess))

        val bareTokenSuccess = """{"code":"200","success":true,"msg":"注册成功","data":"fresh-session-token"}"""
        assertEquals("fresh-session-token", ChargingParser.parseLoginToken(bareTokenSuccess))
        assertEquals(null, ChargingParser.parseLoginMobile(bareTokenSuccess))

        val messageAndFlagSuccess = """{"code":"00000","success":true,"msg":"登录成功","data":{"token":"fresh-session-token","userMobile":"13900000000"}}"""
        assertEquals("fresh-session-token", ChargingParser.parseLoginToken(messageAndFlagSuccess))
        assertEquals("13900000000", ChargingParser.parseLoginMobile(messageAndFlagSuccess))

        val rejectedExpired = assertThrows(ChargingPayloadException::class.java) {
            ChargingParser.parseLoginToken("""{"code":"-1","success":true,"msg":"验证码已过期,请重新获取","data":{"token":"must-not-be-saved"}}""")
        }
        assertEquals("验证码已过期,请重新获取", rejectedExpired.message)
        val rejectedExplicitFailure = assertThrows(ChargingPayloadException::class.java) {
            ChargingParser.parseLoginToken("""{"code":0,"success":false,"msg":"验证码错误","data":{"token":"must-not-be-saved"}}""")
        }
        assertEquals("验证码错误", rejectedExplicitFailure.message)
    }

    @Test
    fun loginResponses_preserveActionableServerMessageForEmptySuccessPayload() {
        val captchaError = assertThrows(ChargingPayloadException::class.java) {
            ChargingParser.parseLoginToken("""{"code":"1","data":null,"msg":"验证码错误，请重新获取"}""")
        }
        assertEquals("验证码错误，请重新获取", captchaError.message)
        val neutralMessage = assertThrows(ChargingPayloadException::class.java) {
            ChargingParser.parseLoginToken("""{"code":"1","data":null,"msg":"OK"}""")
        }
        assertEquals("登录未返回有效会话，请重新获取验证码", neutralMessage.message)
    }

    @Test
    fun sliderPayload_matchesOfficialRelativeTrackAndRenderedDimensions() {
        val captcha = ChargingSliderCaptcha(
            id = "captcha-1",
            backgroundBase64 = "QUFB",
            templateBase64 = "QkJC",
            backgroundWidth = 320,
            backgroundHeight = 150,
            templateWidth = 54,
            templateHeight = 54,
        )
        val answer = ChargingSliderAnswer(
            captcha = captcha,
            points = listOf(
                ChargingSliderPoint(0, 0, "down", 1_700_000_000_000L),
                ChargingSliderPoint(18, -2, "move", 1_700_000_000_120L),
                ChargingSliderPoint(96, 1, "move", 1_700_000_000_240L),
                ChargingSliderPoint(106, 0, "up", 1_700_000_000_260L),
            ),
            renderedBackgroundWidth = 1080,
            renderedBackgroundHeight = 506,
            renderedTemplateWidth = 176,
            renderedTemplateHeight = 176,
        )

        val data = Json.parseToJsonElement(buildChargingSliderPayload(answer).toString())
            .jsonObject.getValue("data").jsonObject
        assertEquals(1080, data.getValue("bgImageWidth").jsonPrimitive.int)
        assertEquals(506, data.getValue("bgImageHeight").jsonPrimitive.int)
        assertEquals(176, data.getValue("templateImageWidth").jsonPrimitive.int)
        assertEquals(176, data.getValue("templateImageHeight").jsonPrimitive.int)
        assertEquals(1_700_000_000_000L, data.getValue("startTime").jsonPrimitive.content.toLong())
        assertEquals(1_700_000_000_260L, data.getValue("stopTime").jsonPrimitive.content.toLong())
        val tracks = data.getValue("trackList").jsonArray.map { it.jsonObject }
        assertEquals(listOf(0, 120, 240, 260), tracks.map { it.getValue("t").jsonPrimitive.int })
        assertEquals(listOf(0, 18, 96, 106), tracks.map { it.getValue("x").jsonPrimitive.int })
        assertEquals(listOf(0, -2, 1, 0), tracks.map { it.getValue("y").jsonPrimitive.int })
        assertEquals(listOf("down", "move", "move", "up"), tracks.map { it.getValue("type").jsonPrimitive.content })
    }

    @Test
    fun parseChargingActionResults_distinguishSuccessAndFailure() {
        val success = ChargingParser.parseOpenResult(
            """{"code":"1","success":true,"data":{"recordId":1588564846,"state":true,"message":"启动成功"}}""",
        )
        assertEquals(1588564846L, success.recordId)
        assertEquals("启动成功", success.message)
        assertThrows(ChargingPayloadException::class.java) {
            ChargingParser.parseOpenResult("""{"code":"1","data":{"state":false,"recordId":0,"message":"请先插好充电器"}}""")
        }
        val expired = assertThrows(ChargingPayloadException::class.java) {
            ChargingParser.parseOpenResult("""{"code":"A0340","msg":"登录过期","success":false}""")
        }
        assertEquals("A0340", expired.serverCode)
        assertEquals("停止成功", ChargingParser.parseStopResult("""{"code":"1","data":"停止成功"}"""))
        assertEquals("结束指令已受理", ChargingParser.parseStopResult("""{"code":"1","data":{"message":"结束指令已受理"}}"""))
        assertEquals("已发送结束指令", ChargingParser.parseStopResult("""{"code":"1","data":null,"msg":"成功"}"""))
    }
}
