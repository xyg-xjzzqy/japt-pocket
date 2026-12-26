package com.japt.pocket.v2.widgets

import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.data.widget.CampusOverviewWidgetSnapshot
import com.japt.pocket.v2.data.widget.CountdownWidgetSnapshot
import com.japt.pocket.v2.data.widget.PARCEL_WIDGET_PICKUP_TTL_MS
import com.japt.pocket.v2.data.widget.ParcelWidgetItem
import com.japt.pocket.v2.data.widget.ParcelWidgetSnapshot
import com.japt.pocket.v2.data.widget.ScheduleWidgetSnapshot
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

data class ScheduleWidgetContent(
    val kicker: String,
    val title: String,
    val meta: String,
    val footer: String,
)

data class ScheduleAgendaEntry(
    val title: String,
    val meta: String,
    val compactLine: String,
)

data class ScheduleWidgetRichContent(
    val base: ScheduleWidgetContent,
    val shortTime: String,
    val shortRoom: String,
    val followingLines: List<String>,
    val agendaKicker: String,
    val agendaHeading: String,
    val agendaEntries: List<ScheduleAgendaEntry>,
)

data class ParcelWidgetContent(
    val title: String,
    val meta: String,
    val footer: String,
)

data class ParcelRowContent(
    val stationLine: String,
    val badge: String,
)

data class ParcelWidgetRichContent(
    val base: ParcelWidgetContent,
    val primaryCode: String,
    val primaryStation: String,
    val rows: List<ParcelRowContent>,
)

data class CampusOverviewWidgetContent(
    val balanceText: String,
    val electricityText: String,
    val electricityLow: Boolean,
    val roomText: String,
    val nextLabel: String,
    val nextTitle: String,
    val nextSub: String,
    val examTitle: String,
    val examBadge: String,
    val updatedText: String,
)

data class CountdownRowContent(
    val title: String,
    val daysBadge: String,
    val meta: String,
)

data class CountdownWidgetContent(
    val kicker: String,
    val primaryDays: String,
    val primaryTitle: String,
    val primaryMeta: String,
    val totalBadge: String,
    val upcomingRows: List<CountdownRowContent>,
    val urgent: Boolean,
)

/** 小组件文案纯函数，便于单测；课表与考试按校园时区显示，不随设备差旅时区改变上课时间。 */
object WidgetContentFactory {
    /** 取件码只在有限时间内展示；超时后桌面隐藏旧码，提示打开 App 重新同步。 */
    const val PARCEL_SNAPSHOT_TTL_MS = PARCEL_WIDGET_PICKUP_TTL_MS
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")
    private val shortDateFormat = DateTimeFormatter.ofPattern("M月d日")
    private val weekdays = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

    fun schedule(
        snapshot: ScheduleWidgetSnapshot,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = CampusTime.ZONE,
    ): ScheduleWidgetContent {
        val next = snapshot.sessions.firstOrNull { it.startEpochMs > nowMs }
            ?: return ScheduleWidgetContent(
                kicker = "下一节",
                title = "近期暂无课程",
                meta = "打开吉通，同步最新课表",
                footer = snapshot.semesterName.ifBlank { "吉通 · 课表小组件" },
            )
        val start = Instant.ofEpochMilli(next.startEpochMs).atZone(zone)
        val end = Instant.ofEpochMilli(next.endEpochMs).atZone(zone)
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val dayLabel = dayLabelFor(start.toLocalDate(), today)
        val room = next.room.ifBlank { "上课地点待定" }
        val update = Instant.ofEpochMilli(snapshot.updatedAtMs).atZone(zone).format(timeFormat)
        return ScheduleWidgetContent(
            kicker = "下一节 · $dayLabel",
            title = next.courseName,
            meta = "${start.format(timeFormat)}–${end.format(timeFormat)} · $room",
            footer = snapshot.semesterName.takeIf { it.isNotBlank() }?.let { "$it · $update 更新" }
                ?: "吉通 · $update 更新",
        )
    }

    /** 2×2 / 4×2 / 4×4 多尺寸课表小组件完整数据视图。 */
    fun scheduleRich(
        snapshot: ScheduleWidgetSnapshot,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = CampusTime.ZONE,
    ): ScheduleWidgetRichContent {
        val base = schedule(snapshot, nowMs, zone)
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val upcoming = snapshot.sessions.filter { it.endEpochMs > nowMs }
        val next = upcoming.firstOrNull { it.startEpochMs > nowMs } ?: upcoming.firstOrNull()
        val shortTime = if (next != null) {
            val s = Instant.ofEpochMilli(next.startEpochMs).atZone(zone).format(timeFormat)
            val e = Instant.ofEpochMilli(next.endEpochMs).atZone(zone).format(timeFormat)
            "$s–$e"
        } else {
            "今日空闲"
        }
        val shortRoom = next?.room?.ifBlank { "上课地点待定" } ?: "轻点同步最新课表"

        val following = upcoming
            .drop(if (next != null) 1 else 0)
            .take(2)
            .map { sess ->
                val st = Instant.ofEpochMilli(sess.startEpochMs).atZone(zone)
                val prefix = if (st.toLocalDate() == today) st.format(timeFormat) else "${dayLabelFor(st.toLocalDate(), today)} ${st.format(timeFormat)}"
                "$prefix ${sess.courseName}"
            }

        val todayRemaining = upcoming.filter {
            Instant.ofEpochMilli(it.startEpochMs).atZone(zone).toLocalDate() == today
        }
        val agendaTargetList = if (todayRemaining.isNotEmpty()) {
            todayRemaining
        } else {
            val nextDate = upcoming.firstOrNull()?.let {
                Instant.ofEpochMilli(it.startEpochMs).atZone(zone).toLocalDate()
            }
            if (nextDate != null) {
                upcoming.filter {
                    Instant.ofEpochMilli(it.startEpochMs).atZone(zone).toLocalDate() == nextDate
                }
            } else {
                emptyList()
            }
        }
        val agendaDate = agendaTargetList.firstOrNull()?.let {
            Instant.ofEpochMilli(it.startEpochMs).atZone(zone).toLocalDate()
        } ?: today
        val agendaDayTag = dayLabelFor(agendaDate, today)
        val agendaKicker = "${agendaDate.format(shortDateFormat)} ${weekdays[agendaDate.dayOfWeek.value - 1]} · $agendaDayTag"
        val agendaHeading = if (agendaTargetList.isEmpty()) {
            "近期暂无排课"
        } else {
            "${agendaDayTag}还有 ${agendaTargetList.size} 节课"
        }
        val entries = agendaTargetList.take(4).map { sess ->
            val st = Instant.ofEpochMilli(sess.startEpochMs).atZone(zone).format(timeFormat)
            val et = Instant.ofEpochMilli(sess.endEpochMs).atZone(zone).format(timeFormat)
            val room = sess.room.ifBlank { "地点待定" }
            val sec = sess.sectionLabel.takeIf { it.isNotBlank() }?.let { " · 第${it}节" }.orEmpty()
            ScheduleAgendaEntry(
                title = sess.courseName,
                meta = "$st–$et · $room$sec",
                compactLine = "$st ${sess.courseName}",
            )
        }
        return ScheduleWidgetRichContent(
            base = base,
            shortTime = shortTime,
            shortRoom = shortRoom,
            followingLines = following,
            agendaKicker = agendaKicker,
            agendaHeading = agendaHeading,
            agendaEntries = entries,
        )
    }

    fun parcel(
        snapshot: ParcelWidgetSnapshot,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = CampusTime.ZONE,
    ): ParcelWidgetContent {
        val freshItems = freshParcelItems(snapshot, nowMs)
        if (freshItems.isEmpty()) {
            if (snapshot.items.isNotEmpty() || !isFreshTimestamp(snapshot.updatedAtMs, nowMs)) {
                return ParcelWidgetContent(
                    title = "快递信息待刷新",
                    meta = "打开吉通同步最新取件码",
                    footer = "为保护隐私，超过 6 小时的旧取件码已隐藏",
                )
            }
        }
        val waiting = snapshot.waitingCount.coerceAtLeast(0)
        val transit = snapshot.transitCount.coerceAtLeast(0)
        if (snapshot.needsAttention && waiting == 0) {
            return ParcelWidgetContent(
                title = "快递账号需重新登录",
                meta = "打开吉通重新登录后自动刷新",
                footer = "旧取件码已隐藏，登录后会自动同步",
            )
        }
        val title = when {
            waiting > 0 -> "$waiting 件快递待取"
            transit > 0 -> "$transit 件快递在路上"
            else -> "暂无待取快递"
        }
        val primary = freshItems.firstOrNull { !it.inTransit } ?: freshItems.firstOrNull()
        val meta = if (primary == null) {
            "点击打开取快递，查看实时物流"
        } else {
            buildList {
                add(primary.platformLabel)
                primary.station.takeIf { it.isNotBlank() }?.let(::add)
                if (!primary.inTransit) {
                    primary.pickupCode?.takeIf { it.isNotBlank() }?.let { add("取件码 $it") }
                }
            }.joinToString(" · ").ifEmpty { "点击查看包裹详情" }
        }
        val baseFooter = when {
            waiting > 1 -> "另有 ${waiting - 1} 件待取" + if (transit > 0) " · $transit 件运输中" else ""
            waiting == 1 && transit > 0 -> "另有 $transit 件运输中"
            waiting == 0 && transit > 0 -> "点击打开查看最新物流"
            else -> "点击打开取快递同步最新进度"
        }
        val footer = if (snapshot.needsAttention) "$baseFooter · 部分账号需重新登录" else baseFooter
        return ParcelWidgetContent(title = title, meta = meta, footer = footer)
    }

    /** 2×2 / 4×2 iOS 取快递小组件多件视图，严格沿用 6 小时隐私过期保护。 */
    fun parcelRich(
        snapshot: ParcelWidgetSnapshot,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = CampusTime.ZONE,
    ): ParcelWidgetRichContent {
        val base = parcel(snapshot, nowMs, zone)
        val freshItems = freshParcelItems(snapshot, nowMs)
        val sortedFresh = freshItems.sortedBy { it.inTransit }
        val primary = sortedFresh.firstOrNull()
        val primaryCode = when {
            primary == null -> if (base.title == "暂无待取快递") "全部已取" else "点击刷新"
            !primary.inTransit && !primary.pickupCode.isNullOrBlank() -> primary.pickupCode
            primary.inTransit -> "运输中"
            else -> "待取件"
        }
        val primaryStation = primary?.let {
            listOf(it.platformLabel, it.station).filter { s -> s.isNotBlank() }.joinToString(" · ")
        }?.ifBlank { base.meta } ?: base.meta

        val rows = sortedFresh.take(2).map { item ->
            val stationLine = listOf(item.platformLabel, item.station)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
                .ifBlank { item.platformLabel }
            val badge = if (!item.inTransit && !item.pickupCode.isNullOrBlank()) {
                item.pickupCode
            } else if (item.inTransit) {
                "运输中"
            } else {
                "待取"
            }
            ParcelRowContent(stationLine = stationLine, badge = badge)
        }
        return ParcelWidgetRichContent(
            base = base,
            primaryCode = primaryCode,
            primaryStation = primaryStation,
            rows = rows,
        )
    }

    /** 4×2 / 4×4 iOS 校园概览仪表盘视图（校园卡余额 + 宿舍电量 + 下节课 + 近期考试）。 */
    fun campusOverview(
        overview: CampusOverviewWidgetSnapshot,
        schedule: ScheduleWidgetSnapshot,
        countdowns: CountdownWidgetSnapshot,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = CampusTime.ZONE,
    ): CampusOverviewWidgetContent {
        val balanceText = overview.cardBalanceYuan?.let { "¥%.2f".format(it) } ?: "--"
        val elecVal = overview.electricityKwh
        val electricityText = elecVal?.let { "%.1f 度".format(it) } ?: "--"
        val electricityLow = elecVal != null && elecVal < 20.0
        val roomText = overview.electricityRoom.ifBlank { "轻点查看电费" }

        val sched = schedule(schedule, nowMs, zone)
        val cd = countdown(countdowns, nowMs, zone)

        val latestMs = maxOf(overview.updatedAtMs, schedule.updatedAtMs, countdowns.updatedAtMs)
        val updatedText = if (latestMs > 0L) {
            "${Instant.ofEpochMilli(latestMs).atZone(zone).format(timeFormat)} 更新"
        } else {
            "吉通"
        }
        return CampusOverviewWidgetContent(
            balanceText = balanceText,
            electricityText = electricityText,
            electricityLow = electricityLow,
            roomText = roomText,
            nextLabel = sched.kicker,
            nextTitle = sched.title,
            nextSub = sched.meta,
            examTitle = cd.primaryTitle,
            examBadge = cd.primaryDays,
            updatedText = updatedText,
        )
    }

    /** 2×2 / 4×2 iOS 考试与重要 DDL 倒计时视图。 */
    fun countdown(
        snapshot: CountdownWidgetSnapshot,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = CampusTime.ZONE,
    ): CountdownWidgetContent {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val active = snapshot.items.mapNotNull { item ->
            val target = runCatching { LocalDate.parse(item.date) }.getOrNull() ?: return@mapNotNull null
            val days = ChronoUnit.DAYS.between(today, target)
            if (days < 0L) return@mapNotNull null
            item to days
        }.sortedWith(compareByDescending<Pair<com.japt.pocket.v2.data.widget.CountdownWidgetItem, Long>> { it.first.pinned }
            .thenBy { it.second }
            .thenBy { it.first.time })

        if (active.isEmpty()) {
            return CountdownWidgetContent(
                kicker = "考试倒计时",
                primaryDays = "暂无",
                primaryTitle = "暂无近期考试或 DDL",
                primaryMeta = "打开吉通同步考试安排",
                totalBadge = "0 项",
                upcomingRows = emptyList(),
                urgent = false,
            )
        }
        val (first, firstDays) = active.first()
        val firstBadge = formatDaysBadge(firstDays)
        val firstMeta = buildList {
            add(first.date.removePrefix("${today.year}-"))
            first.time.takeIf { it.isNotBlank() }?.let(::add)
            first.location.takeIf { it.isNotBlank() }?.let(::add)
        }.joinToString(" · ")
        val rows = active.drop(1).take(2).map { (item, days) ->
            CountdownRowContent(
                title = item.title,
                daysBadge = formatDaysBadge(days),
                meta = item.date.removePrefix("${today.year}-"),
            )
        }
        return CountdownWidgetContent(
            kicker = "${first.categoryLabel}倒计时",
            primaryDays = firstBadge,
            primaryTitle = first.title,
            primaryMeta = firstMeta,
            totalBadge = "共 ${active.size} 项",
            upcomingRows = rows,
            urgent = firstDays <= 3L,
        )
    }

    private fun formatDaysBadge(days: Long): String = when (days) {
        0L -> "今天"
        1L -> "明天"
        else -> "$days 天"
    }

    private fun dayLabelFor(target: LocalDate, today: LocalDate): String = when (target) {
        today -> "今天"
        today.plusDays(1) -> "明天"
        else -> weekdays.getOrElse(target.dayOfWeek.value - 1) {
            "${target.monthValue}月${target.dayOfMonth}日"
        }
    }

    private fun isFreshTimestamp(fetchedAtMs: Long, nowMs: Long): Boolean =
        fetchedAtMs > 0L && fetchedAtMs <= nowMs && nowMs - fetchedAtMs <= PARCEL_SNAPSHOT_TTL_MS

    private fun freshParcelItems(snapshot: ParcelWidgetSnapshot, nowMs: Long): List<ParcelWidgetItem> {
        fun itemFetchedAt(item: ParcelWidgetItem): Long =
            item.updatedAtMs.takeIf { it > 0L } ?: snapshot.updatedAtMs
        return snapshot.items.filter { isFreshTimestamp(itemFetchedAt(it), nowMs) }
    }
}
