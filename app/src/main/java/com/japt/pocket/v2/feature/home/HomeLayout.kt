package com.japt.pocket.v2.feature.home

import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.MorphGlyph

/**
 * 首页可自定义的卡片区块。
 *
 * [key] 会写入本地偏好，发布后不要改名；新增区块会被自动追加到旧配置末尾。
 */
enum class HomeSection(
    val key: String,
    val title: String,
    val description: String,
    val icon: MorphGlyph,
) {
    HERO_STATUS("hero_status", "Hero 小组件", "校园状态与下一节课的堆叠卡片", AppIcons.AutoAwesome),
    QUICK_ROW("quick_row", "快捷入口", "可展开为两排的自定义快捷方式", AppIcons.GridOutlined),
    CLASS_FOCUS("class_focus", "课程焦点卡", "正在上课、空课表等状态提示", AppIcons.Schedule),
    COUNTDOWN_STRIP("countdown_strip", "倒计时提醒", "临近考试与截止日期的提醒条", AppIcons.Timer),
    METRICS_STRIP("metrics_strip", "校园概览", "余额、借阅与今日课程统计", AppIcons.TrendingUp),
    OVERVIEW_STALE_BANNER("overview_stale_banner", "数据提示条", "部分校园数据未更新时的提醒", AppIcons.Info),
    ELECTRICITY_STRIP("electricity_strip", "宿舍电量", "低电量友好的用电提醒条", AppIcons.Bolt),
    TODAY_TIMELINE("today_timeline", "今日时间轴", "今天全部课程的简洁时间轴", AppIcons.EventNote),
    NOTICES("notices", "校园动态", "最新通知公告的简洁列表", AppIcons.Campaign),
    ;

    companion object {
        val defaultOrder: List<HomeSection> = entries.toList()
    }
}

/**
 * 首页布局偏好：完整排序 + 隐藏集合。
 *
 * 解析时始终保留全部已知区块并自动补齐缺失项，因此损坏的偏好或缺席的新区块
 * 都不会让首页丢失功能。与 Compose 解耦，便于单元测试。
 */
data class HomeLayout(
    val order: List<HomeSection> = HomeSection.defaultOrder,
    val hidden: Set<HomeSection> = emptySet(),
) {
    fun normalized(): HomeLayout {
        val seen = LinkedHashSet<HomeSection>(HomeSection.entries.size)
        order.forEach { if (it in HomeSection.entries) seen += it }
        HomeSection.defaultOrder.forEach { seen += it }
        return copy(
            order = seen.toList(),
            hidden = hidden.filterTo(LinkedHashSet()) { it in HomeSection.entries },
        )
    }

    fun visibleOrder(): List<HomeSection> = normalized().order.filterNot { it in hidden }

    fun move(section: HomeSection, toIndex: Int): HomeLayout {
        val current = normalized()
        val from = current.order.indexOf(section)
        if (from < 0 || current.order.isEmpty()) return current
        val target = toIndex.coerceIn(current.order.indices)
        if (from == target) return current
        val reordered = current.order.toMutableList().also {
            it.removeAt(from)
            it.add(target, section)
        }
        return current.copy(order = reordered)
    }

    fun toggleHidden(section: HomeSection): HomeLayout {
        val current = normalized()
        val updated = current.hidden.toMutableSet().also {
            if (!it.add(section)) it.remove(section)
        }
        return current.copy(hidden = updated)
    }

    fun encodeOrder(): String = normalized().order.joinToString(",") { it.key }

    fun encodeHidden(): String = normalized().let { safe ->
        safe.order.filter { it in safe.hidden }.joinToString(",") { it.key }
    }

    companion object {
        fun decode(orderRaw: String?, hiddenRaw: String?): HomeLayout {
            val byKey = HomeSection.entries.associateBy { it.key }
            val parsedOrder = orderRaw.orEmpty()
                .split(',')
                .mapNotNull { byKey[it.trim()] }
            val parsedHidden = hiddenRaw.orEmpty()
                .split(',')
                .mapNotNull { byKey[it.trim()] }
                .toSet()
            return HomeLayout(order = parsedOrder, hidden = parsedHidden).normalized()
        }
    }
}
