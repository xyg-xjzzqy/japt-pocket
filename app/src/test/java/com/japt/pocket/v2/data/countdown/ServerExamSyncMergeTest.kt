package com.japt.pocket.v2.data.countdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ServerExamSyncMergeTest {

    private val today = LocalDate.of(2026, 12, 25)

    @Test
    fun syncPreservesManualCountdownsAndUserModifiedServerExams() {
        val manual = CampusCountdown(
            id = "manual_1",
            title = "四级报名截止",
            category = CountdownCategory.DDL,
            date = "2027-01-02",
        )
        val editedServer = CampusCountdown(
            id = "srv_1",
            title = "职业英语1（我改的考场）",
            category = CountdownCategory.EXAM,
            date = "2027-01-04",
            time = "09:00-11:00",
            location = "手动改到A205",
            sourceKey = "srv_exam_eng",
            userModified = true,
            pinned = true,
        )
        val unmodifiedServer = CampusCountdown(
            id = "srv_2",
            title = "应用数学",
            category = CountdownCategory.EXAM,
            date = "2027-01-04",
            time = "14:00-16:00",
            location = "旧教室",
            sourceKey = "srv_exam_math",
            userModified = false,
            pinned = true,
        )
        val current = CountdownSnapshot(
            items = listOf(manual, editedServer, unmodifiedServer),
            syncMeta = ServerExamSyncMeta(
                term = "2026-2027第1学期",
                selectedClassName = "26物联网三(1)班",
                matchedClassName = "26物联网三(1)班",
            ),
            dismissedSourceKeys = setOf("srv_exam_deleted"),
        )

        val incoming = listOf(
            CampusCountdown(
                title = "职业英语1",
                date = "2027-01-04",
                time = "09:00-11:00",
                location = "3号教学楼A201",
                sourceKey = "srv_exam_eng",
            ),
            CampusCountdown(
                title = "应用数学",
                date = "2027-01-04",
                time = "14:00-16:00",
                location = "4号教学楼B203",
                sourceKey = "srv_exam_math",
            ),
            CampusCountdown(
                title = "已删掉的选修考",
                date = "2027-01-05",
                sourceKey = "srv_exam_deleted",
            ),
            CampusCountdown(
                title = "新增实训考",
                date = "2027-01-06",
                location = "实训楼301",
                sourceKey = "srv_exam_new",
            ),
        )

        val merged = CountdownRepository.mergeServerExams(
            current = current,
            incoming = incoming,
            meta = ServerExamSyncMeta(
                term = "2026-2027第1学期",
                selectedClassName = "26物联网三(1)班",
                matchedClassName = "26物联网三(1)班",
            ),
            resetUserOverrides = false,
            today = today,
        )

        // 手动倒计时保留
        assertTrue(merged.items.any { it.id == "manual_1" })
        // 用户手动修改的服务器考试不被覆盖
        val eng = merged.items.first { it.sourceKey == "srv_exam_eng" }
        assertEquals("手动改到A205", eng.location)
        assertTrue(eng.userModified)
        assertTrue(eng.pinned)
        // 未手动修改的服务器考试随服务器更新且保留原 id 与置顶状态
        val math = merged.items.first { it.sourceKey == "srv_exam_math" }
        assertEquals("srv_2", math.id)
        assertEquals("4号教学楼B203", math.location)
        assertFalse(math.userModified)
        assertTrue(math.pinned)
        // 用户删除过的服务器考试不会复活
        assertFalse(merged.items.any { it.sourceKey == "srv_exam_deleted" })
        // 新增考试正常写入
        assertTrue(merged.items.any { it.sourceKey == "srv_exam_new" })
    }

    @Test
    fun resetOverridesAndClassSwitchReplaceOldServerItemsCleanly() {
        val manual = CampusCountdown(id = "m1", title = "毕业论文", date = "2027-02-01")
        val oldEdited = CampusCountdown(
            id = "s1",
            title = "旧改考场",
            date = "2027-01-04",
            location = "自填教室",
            sourceKey = "srv_exam_1",
            userModified = true,
        )
        val current = CountdownSnapshot(
            items = listOf(manual, oldEdited),
            syncMeta = ServerExamSyncMeta(matchedClassName = "26物联网三(1)班"),
            dismissedSourceKeys = setOf("srv_exam_2"),
        )
        val incoming = listOf(
            CampusCountdown(title = "原版英语", date = "2027-01-04", location = "A201", sourceKey = "srv_exam_1"),
            CampusCountdown(title = "原版数学", date = "2027-01-05", location = "B203", sourceKey = "srv_exam_2"),
        )

        val reset = CountdownRepository.mergeServerExams(
            current = current,
            incoming = incoming,
            meta = ServerExamSyncMeta(matchedClassName = "26物联网三(1)班"),
            resetUserOverrides = true,
            today = today,
        )
        assertTrue(reset.dismissedSourceKeys.isEmpty())
        assertEquals(3, reset.items.size)
        val restored = reset.items.first { it.sourceKey == "srv_exam_1" }
        assertEquals("A201", restored.location)
        assertFalse(restored.userModified)

        // 切换班级时清掉旧班考试，仅保留用户手动倒计时 + 新班考试
        val switched = CountdownRepository.mergeServerExams(
            current = current,
            incoming = listOf(
                CampusCountdown(title = "软件班C语言", date = "2027-01-04", location = "A1-101", sourceKey = "srv_exam_c"),
            ),
            meta = ServerExamSyncMeta(matchedClassName = "26软件三(1)班"),
            resetUserOverrides = false,
            today = today,
        )
        assertEquals(2, switched.items.size)
        assertTrue(switched.items.any { it.id == "m1" })
        assertTrue(switched.items.any { it.sourceKey == "srv_exam_c" })
    }
}
