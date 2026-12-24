package com.japt.pocket.v2.data.electricity

import com.japt.pocket.v2.core.error.AppError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 智能水电纯 JVM 回归：
 * - 电表筛选严格排除 bt=1（冷水/预付费）与 bt=2（热水）以及设备名含水表的条目；
 *   只有水表/没有电表时必须报错或跳过房间，绝不能把剩余水量当 kWh；
 * - 缓存 key 由 CAS 账号 + 完美校园手机号 scope 与电表身份（模式/学校/学号或缴费项目/roomVerify）共同隔离；
 * - 均值把 0 度日计入分母，避免只对“有用电的天”求平均而高估日均；
 * - 云缴费/智能水电业务失败抛错，不返回可落盘的伪成功读数。
 */
class ElectricitySafetyTest {

    private fun arr(raw: String): List<JsonObject> =
        (Json.parseToJsonElement(raw) as JsonArray).map { it as JsonObject }

    private fun assertParseFailure(contains: String? = null, block: () -> Unit): AppError.Parse {
        try {
            block()
        } catch (e: AppError.Parse) {
            if (contains != null) {
                assertTrue("错误文案应包含 [$contains]，实际: ${e.message}", e.message.orEmpty().contains(contains))
            }
            return e
        }
        throw AssertionError("预期 AppError.Parse，但调用成功返回")
    }

    // ---------- 水表过滤 bt=1/bt=2 ----------

    @Test
    fun pickElectricityItemRejectsBothColdAndHotWaterEvenWhenAlone() {
        val onlyCold = arr("""[{"bussnesstype":"1","devicename":"冷水表","odd":"88.0"}]""")
        assertNull(ElectricityRepository.pickElectricityItem(onlyCold))

        val onlyHot = arr("""[{"bussnesstype":"2","devicename":"热水表","odd":"66.0"}]""")
        assertNull(ElectricityRepository.pickElectricityItem(onlyHot))

        val onlyHotAlias = arr("""[{"businesstype":"2","devicename":"浴室表","quantity":"12.0"}]""")
        assertNull(ElectricityRepository.pickElectricityItem(onlyHotAlias))

        val onlyNamedWater = arr(
            """[{"bussnesstype":"0","devicename":"宿舍水表","odd":"9.9"},{"bussnesstype":"9","devicename":"热水表","odd":"8.8"},{"bussnesstype":"9","devicename":"直饮水冷水","odd":"7.7"}]""",
        )
        assertNull(ElectricityRepository.pickElectricityItem(onlyNamedWater))
        assertNull(ElectricityRepository.pickElectricityItem(emptyList()))
    }

    @Test
    fun pickElectricityItemPrefersRealElectricMeterOverWaterAndUnknownDevices() {
        val items = arr(
            """[
              {"bussnesstype":"1","devicename":"冷水水表","odd":"99.0"},
              {"bussnesstype":"2","devicename":"热水表","odd":"33.0"},
              {"bussnesstype":"9","devicename":"走廊阀","odd":"5.0"},
              {"businesstype":"0","devicename":"宿舍电表","odd":"56.7"}
            ]""",
        )
        val picked = ElectricityRepository.pickElectricityItem(items)
        assertNotNull(picked)
        assertEquals("宿舍电表", picked!!["devicename"]?.let { (it as kotlinx.serialization.json.JsonPrimitive).content })
        assertTrue(ElectricityRepository.isWaterMeterItem(items[0]))
        assertTrue(ElectricityRepository.isWaterMeterItem(items[1]))
        assertFalse(ElectricityRepository.isWaterMeterItem(items[2]))
        assertFalse(ElectricityRepository.isWaterMeterItem(items[3]))
    }

    @Test
    fun swaeIndexParsesElectricityAndKeepsWaterMeterSeparate() {
        val raw = """
            {"result_":"true","code_":"0","body":{"result":"0","roomfullname":"1号楼101",
              "modlist":[
                {"bussnesstype":"1","devicename":"冷水表","odd":"120.5","todayuse":"1.2"},
                {"bussnesstype":"2","devicename":"热水表","odd":"30.2","todayuse":"0.5"},
                {"bussnesstype":"0","devicename":"宿舍电表","odd":"56.78","todayuse":"2.5","price":"0.52","status":"1",
                 "weekuselist":[
                   {"daydate":"2026-12-17","weekday":"周四","dayuse":"4.0"},
                   {"daydate":"2026-12-18","weekday":"周五","dayuse":"0"}
                 ]}
              ]}}
        """.trimIndent()
        val res = ElectricityRepository.parseSwaeIndexResult(raw, "fallback")
        assertEquals(56.78, res.reading.remainingKwh, 0.0)
        assertEquals("1号楼101", res.reading.roomFullName)
        assertEquals(2.5, res.reading.todayUseKwh!!, 0.0)
        assertEquals(0.52, res.reading.unitPriceYuan!!, 0.0)
        assertEquals("正常送电", res.reading.lineStatusLabel)
        assertEquals("智能水电免登录", res.reading.sourceLabel)
        assertEquals(listOf(4.0, 0.0), res.weekly.map { it.dayUseKwh })

        // bt=1 与 bt=2 都识别为水表，水量只进入水表字段，不污染电量
        val water = res.waterMeter
        assertNotNull(water)
        assertEquals(120.5, water!!.remainingTons, 0.0)
        assertEquals(1.2, water.todayUseTons!!, 0.0)
    }

    @Test
    fun swaeIndexAcceptsBt2AsWaterMeter() {
        val raw = """
            {"result_":"true","code_":"0","body":{"result":"0","roomfullname":"2号楼202",
              "modlist":[
                {"bussnesstype":"2","devicename":"热水表","odd":"7.75","todayuse":"0.3","price":"30"},
                {"bussnesstype":"0","devicename":"宿舍电表","odd":"20.5"}
              ]}}
        """.trimIndent()
        val res = ElectricityRepository.parseSwaeIndexResult(raw, "fallback")
        assertEquals(20.5, res.reading.remainingKwh, 0.0)
        assertNotNull(res.waterMeter)
        assertEquals(7.75, res.waterMeter!!.remainingTons, 0.0)
        assertEquals("热水表", res.waterMeter!!.deviceName)
    }

    @Test
    fun swaeIndexWithOnlyWaterNeverFallsBackToWaterAsKwh() {
        // modlist 仅含水表，body 自身有 odd（很可能是汇总/脏数据）也不得回退使用
        val onlyWater = """
            {"result_":"true","code_":"0","body":{"result":"0","roomfullname":"3号楼303","odd":"999.9",
              "modlist":[
                {"bussnesstype":"1","devicename":"冷水表","odd":"45.0"},
                {"bussnesstype":"2","devicename":"热水表","odd":"12.0"}
              ]}}
        """.trimIndent()
        assertParseFailure("电表") { ElectricityRepository.parseSwaeIndexResult(onlyWater, "fallback") }

        // detaillist 仅含水表同样不得回退
        val detailOnlyWater = """
            {"result_":"true","code_":"0","body":{"result":"0","roomfullname":"3号楼304",
              "detaillist":[{"bussnesstype":"2","devicename":"热水表","quantity":"8.8"}]}}
        """.trimIndent()
        assertParseFailure { ElectricityRepository.parseSwaeIndexResult(detailOnlyWater, "fallback") }

        // 顶层本身标记为水表（bt=2）也不能被当作单表电表响应
        val topLevelWater = """
            {"result_":"true","code_":"0","body":{"result":"0","roomfullname":"3号楼305","bussnesstype":"2","odd":"6.6"}}
        """.trimIndent()
        assertParseFailure { ElectricityRepository.parseSwaeIndexResult(topLevelWater, "fallback") }
    }

    @Test
    fun swaeIndexBusinessFailureAndMissingReadingThrow() {
        assertParseFailure("token") {
            ElectricityRepository.parseSwaeIndexResult("""{"result_":"false","message_":"token invalid"}""", "x")
        }
        assertParseFailure {
            ElectricityRepository.parseSwaeIndexResult("""{"code_":"500","message_":"服务异常"}""", "x")
        }
        // 业务失败必须原样透出服务端错误文案，即使响应里同时带了看似可用的读数也不能当成功解析
        assertParseFailure("查询失败") {
            ElectricityRepository.parseSwaeIndexResult(
                """{"result_":"true","body":{"result":"1","message":"查询失败","roomfullname":"x","odd":"12.3"}}""",
                "x",
            )
        }
        assertParseFailure("电表") {
            ElectricityRepository.parseSwaeIndexResult("""{"result_":"true","body":{"result":"0","roomfullname":"x"}}""", "x")
        }
        assertParseFailure("剩余电量") {
            ElectricityRepository.parseSwaeIndexResult(
                """{"result_":"true","body":{"result":"0","modlist":[{"bussnesstype":"0","devicename":"宿舍电表"}]}}""",
                "x",
            )
        }
        assertParseFailure {
            ElectricityRepository.parseSwaeIndexResult("<html>502</html>", "x")
        }
    }

    @Test
    fun bindRoomResponseDropsRoomsWithOnlyWaterMeters() {
        val raw = """
            {"result_":"true","code_":"0","body":{"result":"0","existflag":"1","roomlist":[
              {"roomverify":"R1","roomfullname":"1号楼101","detaillist":[
                {"bussnesstype":"1","devicename":"冷水水表","odd":"88.8"},
                {"bussnesstype":"2","devicename":"热水表","odd":"33.3"},
                {"bussnesstype":"0","devicename":"电表","odd":"12.50","use":"100.0","status":"1"}
              ]},
              {"roomverify":"R2","roomfullname":"1号楼102","detaillist":[
                {"bussnesstype":"1","devicename":"冷水表","odd":"50.0"},
                {"bussnesstype":"2","devicename":"热水表","odd":"20.0"}
              ]},
              {"roomverify":"R3","roomfullname":"1号楼103","detaillist":[
                {"bussnesstype":"9","devicename":"热水表","odd":"70.0"}
              ]},
              {"roomverify":"R4","roomfullname":"1号楼104","bussnesstype":"1","odd":"5.5"},
              {"roomverify":"R5","roomfullname":"1号楼105","odd":"7.5"}
            ]}}
        """.trimIndent()
        val meters = ElectricityRepository.parseGetBindRoomResponse(raw)
        // R1 电表；R5 无明细且顶层未标水表，按电表兼容旧响应；R2 仅水表两枚 / R3 名含水表 / R4 顶层水表均被丢弃
        assertEquals(listOf("R1", "R5"), meters.map { it.roomVerify })
        val r1 = meters[0]
        assertEquals("1号楼101", r1.roomName)
        assertEquals(12.5, r1.remainingKwh!!, 0.0)
        assertEquals(100.0, r1.totalUsedKwh!!, 0.0)
        assertEquals("正常送电", r1.statusLabel)
        assertEquals(7.5, meters[1].remainingKwh!!, 0.0)
    }

    @Test
    fun bindRoomResponseAllWaterBecomesEmptyNotWaterKwh() {
        val raw = """
            {"result_":"true","body":{"result":"0","roomlist":[
              {"roomverify":"R2","roomfullname":"热水房","detaillist":[
                {"bussnesstype":"1","devicename":"冷水表","odd":"50.0"},
                {"bussnesstype":"2","devicename":"热水表","odd":"20.0"}
              ]}
            ]}}
        """.trimIndent()
        assertTrue(ElectricityRepository.parseGetBindRoomResponse(raw).isEmpty())
    }

    @Test
    fun bindRoomResponseBusinessFailuresThrow() {
        assertParseFailure("学校编码不存在") {
            ElectricityRepository.parseGetBindRoomResponse("""{"result_":"false","message_":"学校编码不存在"}""")
        }
        assertParseFailure {
            ElectricityRepository.parseGetBindRoomResponse("""{"result_":"true","code_":"500","message_":"服务异常"}""")
        }
        assertParseFailure {
            ElectricityRepository.parseGetBindRoomResponse("""{"result_":"true","body":{"result":"1","message":"查询失败"}}""")
        }
        assertParseFailure {
            ElectricityRepository.parseGetBindRoomResponse("not-json")
        }
        assertTrue(
            ElectricityRepository.parseGetBindRoomResponse("""{"result_":"true","body":{"result":"0","existflag":"0"}}""").isEmpty(),
        )
    }

    // ---------- 缓存键隔离：账号 + 电表/房间 ----------

    @Test
    fun cacheScopeIsolatesCasAccountsAndWanxiaoPhones() {
        val s1 = ElectricityRepository.electricityAccountScope("20240001", "13800000001")
        val s2 = ElectricityRepository.electricityAccountScope("20240002", "13800000001")
        val s3 = ElectricityRepository.electricityAccountScope("20240001", "13800000002")
        val anon1 = ElectricityRepository.electricityAccountScope(null, null)
        val anon2 = ElectricityRepository.electricityAccountScope("  ", "")
        assertNotEquals(s1, s2)
        assertNotEquals(s1, s3)
        assertNotEquals(s2, s3)
        assertEquals("cas:anon|wx:anon", anon1)
        assertEquals(anon1, anon2)
        assertNotEquals(s1, anon1)
        // trim 后等价
        assertEquals(s1, ElectricityRepository.electricityAccountScope(" 20240001 ", " 13800000001 "))
        // 配置 key 隔离且不含明文账号/手机号
        val k1 = ElectricityRepository.electricityConfigKey(s1)
        val k2 = ElectricityRepository.electricityConfigKey(s2)
        val k3 = ElectricityRepository.electricityConfigKey(s3)
        assertEquals(3, setOf(k1, k2, k3).size)
        assertFalse(k1.contains("20240001"))
        assertFalse(k1.contains("13800000001"))
        assertTrue(k1.startsWith("wanxiao_electricity_config_v2_"))
        assertNotEquals("wanxiao_electricity_snapshot_v1", k1)
    }

    @Test
    fun meterKeyIsolatesRoomSchoolStudentAndModeForSameAccount() {
        val scope = ElectricityRepository.electricityAccountScope("20240001", "13800000001")
        val otherScope = ElectricityRepository.electricityAccountScope("20240002", "13800000001")
        val base = WanxiaoConfig(
            mode = ElectricityMode.DIRECT_ROOM,
            schoolCode = "80442",
            studentAccount = "20240001",
            roomVerify = "R1",
        )
        val otherRoom = base.copy(roomVerify = "R2")
        val emptyRoom = base.copy(roomVerify = "")
        val otherSchool = base.copy(schoolCode = "80443")
        val otherStudent = base.copy(studentAccount = "20240002")
        val cloud = base.copy(mode = ElectricityMode.CLOUD_LOGIN, payProId = "31")
        val cloudSameRoom = cloud.copy(roomVerify = "R2")
        val configs = listOf(base, otherRoom, emptyRoom, otherSchool, otherStudent, cloud, cloudSameRoom)

        val keys = configs.map { ElectricityRepository.electricityMeterKey(scope, it) }
        assertEquals("同账号下不同表/学校/模式必须不同 key", configs.size, keys.toSet().size)
        // 同一电表（忽略展示名/低余额阈值等本地 UI 配置）稳定同 key
        val displayOnlyChanged = base.copy(roomDisplayName = "改了个别名", lowBalanceThreshold = 30.0)
        assertEquals(keys[0], ElectricityRepository.electricityMeterKey(scope, displayOnlyChanged))
        // 换号后即使同一电表配置也不能共用 key
        assertNotEquals(keys[0], ElectricityRepository.electricityMeterKey(otherScope, base))
        // key 中不得出现房间号/学号明文
        assertFalse(keys[0].contains("R1"))
        assertFalse(keys[0].contains("20240001"))
        assertTrue(keys[0].startsWith("wanxiao_electricity_meter_v2_"))
    }

    // ---------- 日均：0 度日计入分母 / 除零与异常值防护 ----------

    @Test
    fun dailyAverageIncludesZeroUseDaysInDenominator() {
        val snap = ElectricitySnapshot(
            weeklyDailyUses = listOf(
                DailyElectricUse("2026-12-13", "周六", 10.0),
                DailyElectricUse("2026-12-14", "周日", 0.0),
                DailyElectricUse("2026-12-15", "周一", 0.0),
                DailyElectricUse("2026-12-16", "周二", 0.0),
                DailyElectricUse("2026-12-17", "周三", 0.0),
                DailyElectricUse("2026-12-18", "周四", 0.0),
                DailyElectricUse("2026-12-19", "周五", 0.0),
            ),
            latest = ElectricityReading(1_700_000_000_000L, "2026-12-19", remainingKwh = 14.0),
        )
        val avg = snap.dailyAverageKwh()!!
        assertEquals(10.0 / 7.0, avg, 1e-9)
        // 旧实现只对 >0.01 的天数求平均会得到 10.0（严重高估）
        assertTrue(avg < 2.0)
        assertEquals(9, snap.estimatedDaysLeft())
    }

    @Test
    fun dailyAverageHandlesAllZeroAndNonFiniteValues() {
        val allZero = ElectricitySnapshot(
            weeklyDailyUses = listOf(
                DailyElectricUse("2026-12-18", "周四", 0.0),
                DailyElectricUse("2026-12-19", "周五", 0.0),
            ),
            latest = ElectricityReading(1_700_000_000_000L, "2026-12-19", remainingKwh = 50.0),
        )
        assertEquals(0.0, allZero.dailyAverageKwh()!!, 0.0)
        assertNull(allZero.estimatedDaysLeft())
        assertTrue(allZero.dailyAverageKwh()!!.isFinite())

        val bad = ElectricitySnapshot(
            weeklyDailyUses = listOf(
                DailyElectricUse("2026-12-17", "周三", Double.NaN),
                DailyElectricUse("2026-12-18", "周四", -3.0),
                DailyElectricUse("2026-12-19", "周五", 4.0),
            ),
        )
        assertEquals(4.0, bad.dailyAverageKwh()!!, 1e-9)
        val noData = ElectricitySnapshot()
        assertNull(noData.dailyAverageKwh())
        assertNull(noData.estimatedDaysLeft())
    }

    @Test
    fun dailyAverageFallsBackToLocalHistoryIgnoringRechargeJump() {
        val day = 86_400_000L
        val base = 1_700_000_000_000L
        val snap = ElectricitySnapshot(
            history = listOf(
                ElectricityReading(base, "d0", 100.0),
                ElectricityReading(base + day, "d1", 90.0), // 用 10 度
                ElectricityReading(base + 2 * day, "d2", 190.0), // 充值跳升，忽略
                ElectricityReading(base + 3 * day, "d3", 180.0), // 用 10 度
            ),
            latest = ElectricityReading(base + 3 * day, "d3", remainingKwh = 180.0),
        )
        assertEquals(10.0, snap.dailyAverageKwh()!!, 1e-6)
        assertEquals(18, snap.estimatedDaysLeft())
        // 只有一条或无有效时间跨度时无法估算，不得除零
        val single = ElectricitySnapshot(
            history = listOf(ElectricityReading(base, "d0", 100.0)),
            latest = ElectricityReading(base, "d0", 100.0),
        )
        assertNull(single.dailyAverageKwh())
        assertNull(single.estimatedDaysLeft())
        // 读数为 0 或负数/NaN 时不能给出剩余天数
        val zeroRemain = snap.copy(latest = ElectricityReading(base, "d", -1.0))
        assertNull(zeroRemain.estimatedDaysLeft())
        val nanRemain = snap.copy(latest = ElectricityReading(base, "d", Double.NaN))
        assertNull(nanRemain.estimatedDaysLeft())
    }

    @Test
    fun mergeHistoryReplacesSameDayAndKeepsOnlyRecentNinety() {
        val old = ElectricityReading(1_000L, "2026-12-18", 20.0)
        val before = ElectricityReading(500L, "2026-12-17", 25.0)
        val latest = ElectricityReading(2_000L, "2026-12-18", 18.0)
        val merged = ElectricityRepository.mergeHistory(listOf(old, before), latest)
        assertEquals(listOf("2026-12-17", "2026-12-18"), merged.map { it.dateKey })
        assertEquals(18.0, merged.last().remainingKwh, 0.0)
        assertEquals(1, merged.count { it.dateKey == "2026-12-18" })

        val many = (1..120).map { ElectricityReading(it * 1_000L, "d$it", 100.0 - it) }
        val trimmed = ElectricityRepository.mergeHistory(many, ElectricityReading(121_000L, "d121", 1.0))
        assertEquals(90, trimmed.size)
        assertEquals("d32", trimmed.first().dateKey)
        assertEquals("d121", trimmed.last().dateKey)
    }

    // ---------- 云缴费业务失败/解析 ----------

    @Test
    fun cloudRoomStateRejectsBusinessFailureAndParsesQuantity() {
        assertParseFailure("会话过期") {
            ElectricityRepository.parseCloudRoomState("""{"returncode":"FAIL","returnmsg":"会话过期"}""", "宿舍A")
        }
        assertParseFailure {
            ElectricityRepository.parseCloudRoomState("""{"code":"-400"}""", "宿舍A")
        }
        assertParseFailure {
            ElectricityRepository.parseCloudRoomState("""{"returncode":"ERROR"}""", "宿舍A")
        }
        assertParseFailure {
            ElectricityRepository.parseCloudRoomState("""{"returncode":"SUCCESS"}""", "宿舍A")
        }
        assertParseFailure {
            ElectricityRepository.parseCloudRoomState("""{"returncode":"SUCCESS","quantity":"暂无"}""", "宿舍A")
        }
        assertParseFailure {
            ElectricityRepository.parseCloudRoomState("not json", "宿舍A")
        }

        val reading = ElectricityRepository.parseCloudRoomState(
            """{"returncode":"SUCCESS","quantity":"12.35kWh","description":"1号楼101"}""",
            "fallback",
        )
        assertEquals(12.35, reading.remainingKwh, 0.0)
        assertEquals("1号楼101", reading.roomFullName)
        assertEquals("完美校园云缴费", reading.sourceLabel)

        val oddFallback = ElectricityRepository.parseCloudRoomState("""{"remain":"7.5度"}""", "fallback")
        assertEquals(7.5, oddFallback.remainingKwh, 0.0)
        assertEquals("fallback", oddFallback.roomFullName)

        // 科学计数法必须作为完整数值解析；旧清洗会把 e/E 删除，使 1e309 变成有限的 1309。
        val scientific = ElectricityRepository.parseCloudRoomState(
            """{"returncode":"SUCCESS","quantity":"1.2e2 kWh"}""",
            "fallback",
        )
        assertEquals(120.0, scientific.remainingKwh, 0.0)
        assertEquals(
            0.001,
            ElectricityRepository.parseCloudRoomState("""{"quantity":"1e-3度"}""", "fallback").remainingKwh,
            0.0,
        )
        assertEquals(
            150.0,
            ElectricityRepository.parseCloudRoomState("""{"odd":"1.5E+2"}""", "fallback").remainingKwh,
            0.0,
        )
        assertParseFailure {
            ElectricityRepository.parseCloudRoomState("""{"returncode":"SUCCESS","quantity":"1e309"}""", "fallback")
        }
        assertParseFailure {
            ElectricityRepository.parseCloudRoomState("""{"quantity":"-1e309kWh"}""", "fallback")
        }
        assertParseFailure {
            // 即使外层是数值字面量，溢出也不得发布为真实读数。
            ElectricityRepository.parseCloudRoomState("""{"returncode":"SUCCESS","quantity":1e309}""", "fallback")
        }
    }
}
