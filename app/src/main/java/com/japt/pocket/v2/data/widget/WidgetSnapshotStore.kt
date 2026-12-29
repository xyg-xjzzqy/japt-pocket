package com.japt.pocket.v2.data.widget

import com.japt.pocket.v2.core.json.AppJson

import android.content.Context
import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.Semester
import com.japt.pocket.v2.domain.schedule.SessionExpander
import com.japt.pocket.v2.domain.schedule.TimeTable
import com.japt.pocket.v2.domain.schedule.TimeTableResolver
import com.japt.pocket.v2.domain.schedule.WeekCalculator
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 桌面小组件使用的脱敏快照：只保存展示所需的课程名/地点/时间，或包裹站点/取件码，
 * 绝不保存账号、Cookie、Token、手机号等登录凭据。
 */
@Serializable
data class ClassWidgetSession(
    val courseId: Long,
    val courseName: String,
    val room: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val sectionLabel: String,
)

@Serializable
data class ScheduleWidgetSnapshot(
    val updatedAtMs: Long = 0L,
    val semesterName: String = "",
    val sessions: List<ClassWidgetSession> = emptyList(),
    /** 生成此快照时的本机账号代次；默认为 0 以兼容升级前写下的旧快照。 */
    val accountGeneration: Long = 0L,
)

@Serializable
data class ParcelWidgetItem(
    val platformLabel: String,
    val station: String,
    val pickupCode: String? = null,
    val inTransit: Boolean = false,
    /** 该包裹所属平台最近一次成功抓取的本机时间；旧快照缺省为 0，展示时回退到快照时间。 */
    val updatedAtMs: Long = 0L,
)

/** 取件码在桌面上的最长展示时长；按包裹所属平台自己的抓取时间计算，不随其它平台刷新续期。 */
const val PARCEL_WIDGET_PICKUP_TTL_MS = 6 * 60 * 60 * 1000L

@Serializable
data class ParcelWidgetSnapshot(
    val updatedAtMs: Long = 0L,
    val waitingCount: Int = 0,
    val transitCount: Int = 0,
    val items: List<ParcelWidgetItem> = emptyList(),
    /** 有平台登录失效：桌面只保留有效账号的数据，并提示重新登录，不展示旧取件码。 */
    val needsAttention: Boolean = false,
    val accountGeneration: Long = 0L,
)

/** 校园概览桌面小组件脱敏快照：仅存余额、剩余电量与房间简称，不存卡号/学号/账号凭据。 */
@Serializable
data class CampusOverviewWidgetSnapshot(
    val updatedAtMs: Long = 0L,
    val cardBalanceYuan: Double? = null,
    val electricityKwh: Double? = null,
    val electricityRoom: String = "",
    val accountGeneration: Long = 0L,
)

/** 考试与 DDL 倒计时小组件条目。 */
@Serializable
data class CountdownWidgetItem(
    val id: String,
    val title: String,
    val categoryLabel: String = "考试",
    val date: String,
    val time: String = "",
    val location: String = "",
    val pinned: Boolean = false,
)

@Serializable
data class CountdownWidgetSnapshot(
    val updatedAtMs: Long = 0L,
    val items: List<CountdownWidgetItem> = emptyList(),
    val accountGeneration: Long = 0L,
)

/**
 * 未来 21 天的实际开课记录（已按教学周、单双周、作息时间表展开），供小组件和课前提醒共用。
 * 纯计算，方便单测；当前学期之外的日期不会生成条目。
 */
object ScheduleSnapshotBuilder {
    fun build(
        semester: Semester,
        courses: List<Course>,
        timeTables: List<TimeTable>,
        now: ZonedDateTime = ZonedDateTime.now(CampusTime.ZONE),
        horizonDays: Int = 21,
    ): ScheduleWidgetSnapshot {
        val zone = CampusTime.ZONE
        val campusNow = now.withZoneSameInstant(zone)
        val today = campusNow.toLocalDate()
        val entries = ArrayList<ClassWidgetSession>()
        for (offset in 0L..horizonDays.coerceAtLeast(0).toLong()) {
            val date = today.plusDays(offset)
            if (WeekCalculator.weekOf(semester, date) <= 0) continue
            val table = TimeTableResolver.resolve(timeTables, date)
            val sessions = SessionExpander.sessionsOn(courses, semester, date, table)
            for (session in sessions) {
                val start = session.start ?: continue
                val end = session.end ?: continue
                if (!end.isAfter(start)) continue
                val startMs = date.atTime(start).atZone(zone).toInstant().toEpochMilli()
                if (startMs <= campusNow.toInstant().toEpochMilli()) continue
                entries += ClassWidgetSession(
                    courseId = session.course.id,
                    courseName = session.course.name.ifBlank { "未命名课程" },
                    room = session.course.room.ifBlank { session.course.campus }.trim(),
                    startEpochMs = startMs,
                    endEpochMs = date.atTime(end).atZone(zone).toInstant().toEpochMilli(),
                    sectionLabel = session.sections.joinToString("-").takeIf { it.isNotBlank() } ?: "课程",
                )
            }
        }
        return ScheduleWidgetSnapshot(
            updatedAtMs = campusNow.toInstant().toEpochMilli(),
            semesterName = semester.label,
            sessions = entries.sortedBy { it.startEpochMs },
        )
    }
}

/** App 私有存储；写入后由对应小组件/提醒调度器刷新。读取失败时降级为空快照，不影响主流程。 */
@Singleton
class WidgetSnapshotStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val appContext = context.applicationContext
    private val prefs by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
    private val json = AppJson.LenientWithDefaults

    /** 跨进程持久化的账号代次；所有读写都在 [WidgetSessionState] 同一把锁下进行。 */
    fun currentGeneration(): Long = WidgetSessionState.withLock { currentGenerationLocked() }

    private fun currentGenerationLocked(): Long = prefs.getLong(KEY_ACCOUNT_GENERATION, 0L)

    fun readSchedule(): ScheduleWidgetSnapshot = WidgetSessionState.withLock {
        val snapshot = decode(KEY_SCHEDULE, ScheduleWidgetSnapshot())
        if (snapshot.accountGeneration == currentGenerationLocked()) snapshot else ScheduleWidgetSnapshot()
    }

    /**
     * 仅当账号代次仍等于构建快照前捕获的代次时提交（同步落盘后再返回）。
     * 同一把锁保证换号清理不会与旧协程的迟到写入交错。
     */
    fun saveScheduleIfCurrent(snapshot: ScheduleWidgetSnapshot, expectedGeneration: Long): Boolean =
        WidgetSessionState.withLock {
            if (snapshot.accountGeneration != expectedGeneration ||
                currentGenerationLocked() != expectedGeneration
            ) {
                return@withLock false
            }
            prefs.edit().putString(KEY_SCHEDULE, json.encodeToString(snapshot)).commit()
        }

    fun readParcels(): ParcelWidgetSnapshot = WidgetSessionState.withLock {
        val snapshot = decode(KEY_PARCELS, ParcelWidgetSnapshot())
        if (snapshot.accountGeneration == currentGenerationLocked()) snapshot else ParcelWidgetSnapshot()
    }

    fun saveParcelsIfCurrent(snapshot: ParcelWidgetSnapshot, expectedGeneration: Long): Boolean =
        WidgetSessionState.withLock {
            if (snapshot.accountGeneration != expectedGeneration ||
                currentGenerationLocked() != expectedGeneration
            ) {
                return@withLock false
            }
            prefs.edit().putString(KEY_PARCELS, json.encodeToString(snapshot)).commit()
        }

    fun readCampusOverview(): CampusOverviewWidgetSnapshot = WidgetSessionState.withLock {
        val snapshot = decode(KEY_CAMPUS_OVERVIEW, CampusOverviewWidgetSnapshot())
        if (snapshot.accountGeneration == currentGenerationLocked()) snapshot else CampusOverviewWidgetSnapshot()
    }

    fun saveCampusOverviewIfCurrent(snapshot: CampusOverviewWidgetSnapshot, expectedGeneration: Long): Boolean =
        WidgetSessionState.withLock {
            if (snapshot.accountGeneration != expectedGeneration ||
                currentGenerationLocked() != expectedGeneration
            ) {
                return@withLock false
            }
            prefs.edit().putString(KEY_CAMPUS_OVERVIEW, json.encodeToString(snapshot)).commit()
        }

    fun readCountdowns(): CountdownWidgetSnapshot = WidgetSessionState.withLock {
        decode(KEY_COUNTDOWNS, CountdownWidgetSnapshot())
    }

    fun saveCountdowns(snapshot: CountdownWidgetSnapshot): Boolean = WidgetSessionState.withLock {
        prefs.edit().putString(KEY_COUNTDOWNS, json.encodeToString(snapshot)).commit()
    }

    /** 调用方必须处于 [WidgetSessionState] 的锁内；先推进代次，再删掉旧快照。 */
    internal fun clearForAccountChangeLocked(): Long {
        val next = currentGenerationLocked() + 1L
        prefs.edit()
            .putLong(KEY_ACCOUNT_GENERATION, next)
            .remove(KEY_SCHEDULE)
            .remove(KEY_PARCELS)
            .remove(KEY_CAMPUS_OVERVIEW)
            .commit()
        return next
    }

    private inline fun <reified T> decode(key: String, fallback: T): T {
        val raw = prefs.getString(key, null) ?: return fallback
        return runCatching { json.decodeFromString<T>(raw) }.getOrDefault(fallback)
    }

    companion object {
        private const val PREFS_NAME = "japt_widget_snapshots"
        private const val KEY_SCHEDULE = "schedule_v1"
        private const val KEY_PARCELS = "parcels_v1"
        private const val KEY_CAMPUS_OVERVIEW = "campus_overview_v1"
        private const val KEY_COUNTDOWNS = "countdowns_v1"
        private const val KEY_ACCOUNT_GENERATION = "account_generation_v1"

        /** 小组件/提醒 Receiver 不是 Hilt 入口，直接以 application context 读取同一份私有存储。 */
        fun from(context: Context): WidgetSnapshotStore =
            WidgetSnapshotStore(context.applicationContext)
    }
}
