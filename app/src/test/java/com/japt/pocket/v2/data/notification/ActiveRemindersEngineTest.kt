package com.japt.pocket.v2.data.notification

import com.japt.pocket.v2.core.time.CampusTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class ActiveRemindersEngineTest {

    @Test
    fun `exam reminder planner creates eve 20_00 and pre-exam 60m alarms with disjoint codes`() {
        val zone = CampusTime.ZONE
        val nowMs = LocalDateTime.of(2027, 1, 5, 10, 0).atZone(zone).toInstant().toEpochMilli()
        val planned = ExamReminderPlanner.plan(
            targets = listOf(
                ExamReminderTarget(
                    id = "ex1",
                    title = "高等数学",
                    date = "2027-01-08",
                    time = "08:30-10:30",
                    location = "1号楼 201",
                ),
                ExamReminderTarget(
                    id = "ex_past",
                    title = "已过考试",
                    date = "2027-01-04",
                    time = "09:00",
                ),
            ),
            nowMs = nowMs,
            zone = zone,
        )

        assertEquals(2, planned.size)
        val eve = planned[0]
        val pre = planned[1]

        assertEquals(ExamReminderStage.EVE, eve.stage)
        assertFalse(eve.bypassQuietHours)
        assertEquals(
            LocalDateTime.of(2027, 1, 7, 20, 0).atZone(zone).toInstant().toEpochMilli(),
            eve.triggerAtMs,
        )
        assertTrue(eve.title.contains("明日考试"))

        assertEquals(ExamReminderStage.PRE_EXAM, pre.stage)
        assertTrue(pre.bypassQuietHours)
        assertEquals(
            LocalDateTime.of(2027, 1, 8, 7, 30).atZone(zone).toInstant().toEpochMilli(),
            pre.triggerAtMs,
        )
        assertTrue(pre.title.contains("1 小时后开考"))
        assertTrue(eve.requestCode >= 90_000 && pre.requestCode >= 90_000)
        assertTrue(eve.requestCode != pre.requestCode)
    }

    @Test
    fun `electricity diff deduplicates per day, escalates to critical, and resets on recharge`() {
        var state = BackgroundAlertState()

        // Drop below 20 kWh -> WARNING fires once
        val d1 = BackgroundAlertDiffEngine.evaluateElectricityAlert(18.5, "3栋402", 20, "2027-01-05", state)
        assertNotNull(d1.notification)
        assertTrue(d1.notification!!.title.contains("低电量"))
        state = d1.nextState

        // Same day still WARNING -> suppressed
        val d2 = BackgroundAlertDiffEngine.evaluateElectricityAlert(16.0, "3栋402", 20, "2027-01-05", state)
        assertNull(d2.notification)
        state = d2.nextState

        // Same day drops below 10 kWh -> escalates to CRITICAL
        val d3 = BackgroundAlertDiffEngine.evaluateElectricityAlert(8.2, "3栋402", 20, "2027-01-05", state)
        assertNotNull(d3.notification)
        assertTrue(d3.notification!!.title.contains("告急"))
        state = d3.nextState

        // Next day still CRITICAL -> alerts once for new day
        val d4 = BackgroundAlertDiffEngine.evaluateElectricityAlert(7.9, "3栋402", 20, "2027-01-06", state)
        assertNotNull(d4.notification)
        state = d4.nextState

        // Recharged above threshold -> resets state cleanly
        val d5 = BackgroundAlertDiffEngine.evaluateElectricityAlert(65.0, "3栋402", 20, "2027-01-06", state)
        assertNull(d5.notification)
        assertEquals(ElectricityAlertTier.NONE, d5.nextState.lastElectricityTier)
    }

    @Test
    fun `approval diff stays silent on initial baseline then notifies on status change or new todo`() {
        val base = BackgroundAlertDiffEngine.evaluateApprovalDiff(
            todos = listOf(ApprovalTodoSnapshot("t1", "学籍核对")),
            affairs = listOf(ApprovalAffairSnapshot("a1", "病假申请", "审批中")),
            state = BackgroundAlertState(),
        )
        assertNull(base.notification)

        val same = BackgroundAlertDiffEngine.evaluateApprovalDiff(
            todos = listOf(ApprovalTodoSnapshot("t1", "学籍核对")),
            affairs = listOf(ApprovalAffairSnapshot("a1", "病假申请", "审批中")),
            state = base.nextState,
        )
        assertNull(same.notification)

        val approved = BackgroundAlertDiffEngine.evaluateApprovalDiff(
            todos = listOf(ApprovalTodoSnapshot("t1", "学籍核对")),
            affairs = listOf(ApprovalAffairSnapshot("a1", "病假申请", "已通过")),
            state = same.nextState,
        )
        assertNotNull(approved.notification)
        assertTrue(approved.notification!!.title.contains("已通过"))
    }

    @Test
    fun `parcel diff stays silent on baseline then notifies only truly new pickup codes`() {
        val p1 = WaitingParcelSnapshot("拼多多", "菜鸟驿站", "3-2-104")
        val p2 = WaitingParcelSnapshot("淘宝", "菜鸟驿站", "5-1-889")

        val base = BackgroundAlertDiffEngine.evaluateParcelDiff(listOf(p1), BackgroundAlertState())
        assertNull(base.notification)

        val noChange = BackgroundAlertDiffEngine.evaluateParcelDiff(listOf(p1), base.nextState)
        assertNull(noChange.notification)

        val added = BackgroundAlertDiffEngine.evaluateParcelDiff(listOf(p1, p2), noChange.nextState)
        assertNotNull(added.notification)
        assertTrue(added.notification!!.title.contains("5-1-889"))

        // Subsequent poll with same two parcels does not re-notify
        val repeated = BackgroundAlertDiffEngine.evaluateParcelDiff(listOf(p1, p2), added.nextState)
        assertNull(repeated.notification)
    }
}
