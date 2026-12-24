package com.japt.pocket.v2.widgets

import com.japt.pocket.v2.data.widget.ParcelWidgetSnapshot
import com.japt.pocket.v2.data.widget.PARCEL_WIDGET_PICKUP_TTL_MS
import com.japt.pocket.v2.data.widget.ScheduleWidgetSnapshot
import com.japt.pocket.v2.core.time.CampusTime
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class ScheduleWidgetContent(
    val kicker: String,
    val title: String,
    val meta: String,
    val footer: String,
)

data class ParcelWidgetContent(
    val title: String,
    val meta: String,
    val footer: String,
)

/** 小组件文案纯函数，便于单测；课表按校园时区显示，不随设备差旅时区改变上课时间。 */
object WidgetContentFactory {
    /** 取件码只在有限时间内展示；超时后桌面隐藏旧码，提示打开 App 重新同步。 */
    const val PARCEL_SNAPSHOT_TTL_MS = PARCEL_WIDGET_PICKUP_TTL_MS
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")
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
        val dayLabel = when (start.toLocalDate()) {
            today -> "今天"
            today.plusDays(1) -> "明天"
            else -> start.toLocalDate().let { date ->
                weekdays.getOrElse(date.dayOfWeek.value - 1) { "${date.monthValue}月${date.dayOfMonth}日" }
            }
        }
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

    fun parcel(
        snapshot: ParcelWidgetSnapshot,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = CampusTime.ZONE,
    ): ParcelWidgetContent {
        fun fresh(fetchedAtMs: Long): Boolean =
            fetchedAtMs > 0L && fetchedAtMs <= nowMs && nowMs - fetchedAtMs <= PARCEL_SNAPSHOT_TTL_MS

        fun refreshedLater(): ParcelWidgetContent {
            return ParcelWidgetContent(
                title = "快递信息待刷新",
                meta = "打开吉通同步最新取件码",
                footer = "为保护隐私，超过 6 小时的旧取件码已隐藏",
            )
        }
        val waiting = snapshot.waitingCount.coerceAtLeast(0)
        val transit = snapshot.transitCount.coerceAtLeast(0)
        // 新快照逐项带所属平台的抓取时间；旧快照没有逐项时间时只回退到它自己的全局时间。
        // 任一其它平台刷新会改全局时间，所以有逐项时间的新快照绝不使用全局时间续期。
        fun itemFetchedAt(item: com.japt.pocket.v2.data.widget.ParcelWidgetItem): Long =
            item.updatedAtMs.takeIf { it > 0L } ?: snapshot.updatedAtMs

        val freshItems = snapshot.items.filter { fresh(itemFetchedAt(it)) }
        if (freshItems.isEmpty()) {
            // 空列表没有旧码可泄露；保留“暂无包裹”的成功空态，只有非空旧数据才提示待刷新。
            // 先判断是否已经过期：数据整体过期时“待刷新”比登录提示更准确，二者都不会泄露旧码。
            if (snapshot.items.isNotEmpty() || !fresh(snapshot.updatedAtMs)) {
                return refreshedLater()
            }
        }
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
        // 只从仍新鲜的项里选主展示；已过期的等待项不能挡住其它平台的在途项。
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
}
