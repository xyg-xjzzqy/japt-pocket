package com.japt.pocket.v2.widgets

import com.aggapp.core.model.ExpressItem
import com.aggapp.core.model.ExpressStatus
import com.aggapp.core.model.Platform
import com.japt.pocket.v2.data.widget.ParcelWidgetSnapshot
import com.japt.pocket.v2.data.widget.ParcelWidgetItem
import com.japt.pocket.v2.data.widget.PARCEL_WIDGET_PICKUP_TTL_MS
import com.japt.pocket.v2.data.widget.ScheduleSnapshotBuilder
import com.japt.pocket.v2.data.widget.ScheduleWidgetSnapshot
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.ScheduleDefaults
import com.japt.pocket.v2.domain.schedule.Semester
import com.japt.pocket.v2.feature.parcel.ParcelCounts
import com.japt.pocket.v2.feature.parcel.ParcelUiState
import com.japt.pocket.v2.feature.parcel.ParcelWidgetSnapshots
import com.japt.pocket.v2.feature.parcel.defaultPlatformStates
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetSnapshotTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val semester = Semester(
        id = 1,
        name = "2026 秋季学期",
        term = 1,
        startDate = "2026-09-07",
        totalWeeks = 18,
        isActive = true,
    )
    private val math = Course(
        id = 7,
        name = "高等数学",
        room = "教学楼 A203",
        day = 1,
        sections = listOf(1, 2),
        weeks = (1..16).toSet(),
        semesterId = 1,
    )

    @Test
    fun scheduleSnapshot_expandsRealTeachingWeeks_andSkipsPastClasses() {
        val builderNow = ZonedDateTime.of(2026, 9, 7, 8, 0, 0, 0, zone)
        val snapshot = ScheduleSnapshotBuilder.build(
            semester = semester,
            courses = listOf(math),
            timeTables = listOf(ScheduleDefaults.defaultTimeTable()),
            now = builderNow,
            horizonDays = 7,
        )
        assertEquals(2, snapshot.sessions.size)
        val first = snapshot.sessions.first()
        assertEquals("高等数学", first.courseName)
        assertEquals("教学楼 A203", first.room)
        assertEquals("1-2", first.sectionLabel)
        assertEquals(
            ZonedDateTime.of(2026, 9, 7, 8, 15, 0, 0, zone).toInstant().toEpochMilli(),
            first.startEpochMs,
        )
        assertEquals(
            ZonedDateTime.of(2026, 9, 7, 9, 55, 0, 0, zone).toInstant().toEpochMilli(),
            first.endEpochMs,
        )

        // 08:20 时今天 08:15 的开始时间已过，不再作为“下一节”，只留下下周一。
        val later = ScheduleSnapshotBuilder.build(
            semester = semester,
            courses = listOf(math),
            timeTables = listOf(ScheduleDefaults.defaultTimeTable()),
            now = ZonedDateTime.of(2026, 9, 7, 8, 20, 0, 0, zone),
            horizonDays = 7,
        )
        assertEquals(1, later.sessions.size)
        assertTrue(later.sessions.single().startEpochMs > builderNow.toInstant().toEpochMilli())
        assertEquals("2026 秋季学期 第1学期", later.semesterName)
    }

    @Test
    fun scheduleSnapshot_excludesWeeksOutsideHorizon_andEmptyWithoutSemester() {
        // horizonDays=7 含今天和未来 7 天，即本周与下周一；第 3 周才上的课不应出现。
        val weekly = math.copy(id = 8, name = "第三周实验", weeks = setOf(3))
        val snapshot = ScheduleSnapshotBuilder.build(
            semester = semester,
            courses = listOf(weekly),
            timeTables = listOf(ScheduleDefaults.defaultTimeTable()),
            now = ZonedDateTime.of(2026, 9, 7, 7, 0, 0, 0, zone),
            horizonDays = 7,
        )
        assertTrue(snapshot.sessions.isEmpty())
        val outOfSemester = ScheduleSnapshotBuilder.build(
            semester = semester,
            courses = listOf(math),
            timeTables = listOf(ScheduleDefaults.defaultTimeTable()),
            now = ZonedDateTime.of(2027, 3, 1, 7, 0, 0, 0, zone),
            horizonDays = 7,
        )
        assertTrue(outOfSemester.sessions.isEmpty())
    }

    @Test
    fun scheduleWidgetContent_formatsTodayAndTomorrow() {
        val snapshot = ScheduleSnapshotBuilder.build(
            semester = semester,
            courses = listOf(math),
            timeTables = listOf(ScheduleDefaults.defaultTimeTable()),
            now = ZonedDateTime.of(2026, 9, 7, 7, 0, 0, 0, zone),
            horizonDays = 1,
        )
        val today = WidgetContentFactory.schedule(
            snapshot,
            nowMs = ZonedDateTime.of(2026, 9, 7, 7, 0, 0, 0, zone).toInstant().toEpochMilli(),
            zone = zone,
        )
        assertEquals("下一节 · 今天", today.kicker)
        assertEquals("高等数学", today.title)
        assertEquals("08:15–09:55 · 教学楼 A203", today.meta)
        assertTrue(today.footer.contains("2026 秋季学期"))

        val tomorrow = WidgetContentFactory.schedule(
            snapshot,
            nowMs = ZonedDateTime.of(2026, 9, 6, 20, 0, 0, 0, zone).toInstant().toEpochMilli(),
            zone = zone,
        )
        assertEquals("下一节 · 明天", tomorrow.kicker)
    }

    @Test
    fun scheduleWidgetContent_handlesEmptySnapshotWithoutThrowing() {
        val content = WidgetContentFactory.schedule(ScheduleWidgetSnapshot(), nowMs = 1L, zone = zone)
        assertEquals("下一节", content.kicker)
        assertEquals("近期暂无课程", content.title)
        assertEquals("吉通 · 课表小组件", content.footer)
    }

    @Test
    fun scheduleSnapshot_andWidgetStayOnCampusWallClockWhenDeviceZoneDiffers() {
        val utcNow = ZonedDateTime.of(2026, 9, 7, 0, 0, 0, 0, ZoneId.of("UTC"))
        val snapshot = ScheduleSnapshotBuilder.build(
            semester = semester,
            courses = listOf(math),
            timeTables = listOf(ScheduleDefaults.defaultTimeTable()),
            now = utcNow,
            horizonDays = 1,
        )
        // 校园 08:15 开课 = UTC 00:15；即使用 UTC 的 now 构快照，也不能把课表当成凌晨 08:15 UTC。
        assertEquals(
            ZonedDateTime.of(2026, 9, 7, 8, 15, 0, 0, zone).toInstant().toEpochMilli(),
            snapshot.sessions.single().startEpochMs,
        )
        val content = WidgetContentFactory.schedule(
            snapshot,
            nowMs = utcNow.toInstant().toEpochMilli(),
        )
        assertEquals("08:15–09:55 · 教学楼 A203", content.meta)
        assertEquals("下一节 · 今天", content.kicker)
    }

    @Test
    fun parcelSnapshot_keepsWaitingPriority_countsTransit_andTrimsFields() {
        val state = ParcelUiState(
            initialized = true,
            platforms = defaultPlatformStates().mapValues { (platform, base) ->
                if (platform == Platform.SF || platform == Platform.TAOBAO ||
                    platform == Platform.PDD || platform == Platform.JD
                ) base.copy(loggedIn = true, supportsList = true, updatedAt = 1234L) else base
            },
            allItems = listOf(
                ExpressItem(id = "sf1", platform = Platform.SF, station = " 顺丰驿站 ", pickupCode = " A-12 ", status = ExpressStatus.WAIT_PICKUP),
                ExpressItem(id = "tb1", platform = Platform.TAOBAO, station = "菜鸟驿站", pickupCode = "3-2-1001", status = ExpressStatus.WAIT_PICKUP),
                ExpressItem(id = "pdd1", platform = Platform.PDD, station = "多多驿站", status = ExpressStatus.IN_TRANSIT),
                ExpressItem(id = "jd1", platform = Platform.JD, station = "", status = ExpressStatus.UNKNOWN),
                ExpressItem(id = "old", platform = Platform.SF, station = "旧站", status = ExpressStatus.PICKED),
            ),
            counts = ParcelCounts(waitPickup = 2, inTransit = 1, unknown = 1, picked = 1),
            lastRefreshAt = 1234L,
        )
        val snapshot = ParcelWidgetSnapshots.build(state, nowMs = 9999L)!!
        assertEquals(1234L, snapshot.updatedAtMs)
        assertEquals(2, snapshot.waitingCount)
        assertEquals(2, snapshot.transitCount)
        assertEquals(listOf("顺丰", "淘宝", "拼多多"), snapshot.items.map { it.platformLabel })
        assertEquals("顺丰驿站", snapshot.items.first().station)
        assertEquals("A-12", snapshot.items.first().pickupCode)
        assertTrue(snapshot.items.none { it.platformLabel == "京东" })
    }

    @Test
    fun parcelWidgetContent_showsPickupCodeAndCounts() {
        val waitingContent = WidgetContentFactory.parcel(
            ParcelWidgetSnapshot(
                updatedAtMs = 10_000L,
                waitingCount = 2,
                transitCount = 1,
                items = listOf(
                    com.japt.pocket.v2.data.widget.ParcelWidgetItem("顺丰", "菜鸟驿站", "A-12", inTransit = false),
                    com.japt.pocket.v2.data.widget.ParcelWidgetItem("淘宝", "兔喜驿站", "3-2-1001", inTransit = false),
                ),
            ),
            nowMs = 10_001L,
        )
        assertEquals("2 件快递待取", waitingContent.title)
        assertEquals("顺丰 · 菜鸟驿站 · 取件码 A-12", waitingContent.meta)
        assertEquals("另有 1 件待取 · 1 件运输中", waitingContent.footer)

        val transitOnly = WidgetContentFactory.parcel(
            ParcelWidgetSnapshot(
                updatedAtMs = 10_000L,
                transitCount = 1,
                items = listOf(com.japt.pocket.v2.data.widget.ParcelWidgetItem("拼多多", "配送中", null, inTransit = true)),
            ),
            nowMs = 10_001L,
        )
        assertEquals("1 件快递在路上", transitOnly.title)
        assertEquals("拼多多 · 配送中", transitOnly.meta)
        assertFalse(transitOnly.meta.contains("取件码"))
    }

    @Test
    fun parcelSnapshot_dropsCachedPickupCodeWhenPlatformNeedsRelogin() {
        val base = ParcelUiState(
            initialized = true,
            platforms = defaultPlatformStates().mapValues { (platform, state) ->
                when (platform) {
                    Platform.SF -> state.copy(loggedIn = true, supportsList = true, needRelogin = true, updatedAt = 10_000L)
                    Platform.PDD -> state.copy(loggedIn = true, supportsList = true, updatedAt = 10_000L)
                    else -> state
                }
            },
            allItems = listOf(
                ExpressItem(id = "sf-old", platform = Platform.SF, station = "顺丰旧驿站", pickupCode = "A-12", status = ExpressStatus.WAIT_PICKUP),
                ExpressItem(id = "pdd-1", platform = Platform.PDD, station = "多多驿站", pickupCode = "B-34", status = ExpressStatus.WAIT_PICKUP),
            ),
            counts = ParcelCounts(waitPickup = 2),
            lastRefreshAt = 10_000L,
        )
        val snapshot = ParcelWidgetSnapshots.build(base, nowMs = 20_000L)!!

        assertTrue(snapshot.needsAttention)
        assertEquals(listOf("拼多多"), snapshot.items.map { it.platformLabel })
        assertEquals(1, snapshot.waitingCount)
        assertFalse(snapshot.items.any { it.pickupCode == "A-12" })
    }

    @Test
    fun parcelWidgetContent_expiredSnapshotHidesPickupCode() {
        val snapshot = ParcelWidgetSnapshot(
            updatedAtMs = 10_000L,
            waitingCount = 2,
            items = listOf(ParcelWidgetItem("顺丰", "驿站", "A-12")),
        )
        val fresh = WidgetContentFactory.parcel(snapshot, nowMs = 10_000L + WidgetContentFactory.PARCEL_SNAPSHOT_TTL_MS)
        assertTrue(fresh.meta.contains("取件码 A-12"))

        val expired = WidgetContentFactory.parcel(
            snapshot,
            nowMs = 10_001L + WidgetContentFactory.PARCEL_SNAPSHOT_TTL_MS,
        )
        assertEquals("快递信息待刷新", expired.title)
        assertFalse(expired.toString().contains("A-12"))
        assertFalse(expired.toString().contains("取件码 A-12"))
    }

    @Test
    fun parcelWidgetContent_onlyInvalidCredentialsDoesNotClaimNothingToPick() {
        val snapshot = ParcelWidgetSnapshot(updatedAtMs = 10_000L, needsAttention = true)
        val content = WidgetContentFactory.parcel(snapshot, nowMs = 10_001L)
        assertEquals("快递账号需重新登录", content.title)
        assertTrue(content.footer.contains("旧取件码已隐藏"))
    }

    @Test
    fun parcelSnapshot_otherPlatformRefreshDoesNotRenewOldCode() {
        val oldFetchedAt = 1_000_000L
        val nowMs = oldFetchedAt + PARCEL_WIDGET_PICKUP_TTL_MS + 1L
        val state = ParcelUiState(
            initialized = true,
            platforms = defaultPlatformStates().mapValues { (platform, base) ->
                when (platform) {
                    Platform.PDD -> base.copy(loggedIn = true, supportsList = true, updatedAt = oldFetchedAt)
                    Platform.TAOBAO -> base.copy(loggedIn = true, supportsList = true, updatedAt = nowMs)
                    else -> base
                }
            },
            allItems = listOf(
                ExpressItem(id = "pdd-old", platform = Platform.PDD, station = "旧多多驿站", pickupCode = "OLD-PDD-CODE", status = ExpressStatus.WAIT_PICKUP),
                ExpressItem(id = "tb-new", platform = Platform.TAOBAO, station = "新菜鸟驿站", pickupCode = "NEW-TB-CODE", status = ExpressStatus.WAIT_PICKUP),
            ),
            counts = ParcelCounts(waitPickup = 2),
            lastRefreshAt = nowMs,
        )

        val snapshot = ParcelWidgetSnapshots.build(state, nowMs = nowMs)!!
        assertEquals(nowMs, snapshot.updatedAtMs)
        assertEquals(oldFetchedAt, snapshot.items.single { it.platformLabel == "拼多多" }.updatedAtMs)
        assertEquals(nowMs, snapshot.items.single { it.platformLabel == "淘宝" }.updatedAtMs)

        // 淘宝刚刷新只延长淘宝自己的取件码；旧实现会把全局时间续成 now，并把更靠前的拼多多旧码展示出来。
        val content = WidgetContentFactory.parcel(snapshot, nowMs = nowMs)
        assertEquals("2 件快递待取", content.title)
        assertEquals("淘宝 · 新菜鸟驿站 · 取件码 NEW-TB-CODE", content.meta)
        assertFalse(content.toString().contains("OLD-PDD-CODE"))
    }

    @Test
    fun parcelSnapshot_offlineAttentionDoesNotRenewOtherPlatformOldCode() {
        val oldFetchedAt = 1_000_000L
        val nowMs = oldFetchedAt + PARCEL_WIDGET_PICKUP_TTL_MS + 1L
        val state = ParcelUiState(
            initialized = true,
            platforms = defaultPlatformStates().mapValues { (platform, base) ->
                when (platform) {
                    Platform.PDD -> base.copy(loggedIn = true, supportsList = true, updatedAt = oldFetchedAt)
                    Platform.SF -> base.copy(
                        loggedIn = true,
                        supportsList = true,
                        needRelogin = true,
                        updatedAt = nowMs,
                    )
                    else -> base
                }
            },
            allItems = listOf(
                ExpressItem(id = "pdd-old", platform = Platform.PDD, station = "旧多多驿站", pickupCode = "OLD-PDD-CODE", status = ExpressStatus.WAIT_PICKUP),
                ExpressItem(id = "sf-old", platform = Platform.SF, station = "旧顺丰驿站", pickupCode = "OLD-SF-CODE", status = ExpressStatus.WAIT_PICKUP),
            ),
            counts = ParcelCounts(waitPickup = 2),
            lastRefreshAt = oldFetchedAt,
        )

        val snapshot = ParcelWidgetSnapshots.build(state, nowMs = nowMs)!!
        assertTrue(snapshot.needsAttention)
        assertEquals(listOf("拼多多"), snapshot.items.map { it.platformLabel })
        assertEquals(oldFetchedAt, snapshot.items.single().updatedAtMs)

        // 顺丰需要重登只代表它掉线，不能让仍展示的拼多多旧码看起来像刚抓取；两者都已过期则全部隐藏。
        val content = WidgetContentFactory.parcel(snapshot, nowMs = nowMs)
        assertEquals("快递信息待刷新", content.title)
        assertFalse(content.toString().contains("OLD-PDD-CODE"))
        assertFalse(content.toString().contains("OLD-SF-CODE"))
    }

    @Test
    fun parcelWidgetContent_freshGlobalTimestampCannotRenewExpiredItemCode() {
        val nowMs = 100_000_000L
        val snapshot = ParcelWidgetSnapshot(
            updatedAtMs = nowMs,
            waitingCount = 1,
            items = listOf(
                ParcelWidgetItem(
                    platformLabel = "顺丰",
                    station = "旧驿站",
                    pickupCode = "OLD-SF-CODE",
                    updatedAtMs = nowMs - PARCEL_WIDGET_PICKUP_TTL_MS - 1L,
                ),
            ),
        )

        val content = WidgetContentFactory.parcel(snapshot, nowMs = nowMs)
        assertEquals("快递信息待刷新", content.title)
        assertFalse(content.toString().contains("OLD-SF-CODE"))
    }

    @Test
    fun parcelWidgetContent_omitsExpiredWaitingCodeAndKeepsFreshTransitItem() {
        val nowMs = 100_000_000L
        val snapshot = ParcelWidgetSnapshot(
            updatedAtMs = nowMs,
            waitingCount = 1,
            transitCount = 1,
            items = listOf(
                ParcelWidgetItem(
                    platformLabel = "拼多多",
                    station = "旧多多驿站",
                    pickupCode = "OLD-PDD-CODE",
                    updatedAtMs = nowMs - PARCEL_WIDGET_PICKUP_TTL_MS - 1L,
                ),
                ParcelWidgetItem(
                    platformLabel = "淘宝",
                    station = "运输中",
                    pickupCode = "IGNORED-TRANSIT-CODE",
                    inTransit = true,
                    updatedAtMs = nowMs,
                ),
            ),
        )

        val content = WidgetContentFactory.parcel(snapshot, nowMs = nowMs)
        assertEquals("淘宝 · 运输中", content.meta)
        assertFalse(content.toString().contains("OLD-PDD-CODE"))
        assertFalse(content.toString().contains("IGNORED-TRANSIT-CODE"))
    }
}
