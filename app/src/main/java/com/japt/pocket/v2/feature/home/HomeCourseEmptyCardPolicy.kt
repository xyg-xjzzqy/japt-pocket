package com.japt.pocket.v2.feature.home

/**
 * 首页课程焦点卡的展示策略：
 * - 有正在上或即将上的课时始终展示课程卡，不受空状态隐藏影响；
 * - 只有“当前/下一节均无课”的空状态卡允许被滑掉，并按本地日期只隐藏当天；
 * - 本地偏好首次读取完成前先不展示空状态卡，避免已隐藏的卡片在冷启动时闪一下。
 */
object HomeCourseEmptyCardPolicy {
    fun hasFeaturedCourse(focus: HomeCourseFocus): Boolean =
        focus.ongoing != null || focus.next != null

    fun shouldShowCard(
        focus: HomeCourseFocus,
        prefsLoaded: Boolean,
        dismissedDate: String?,
        todayKey: String,
    ): Boolean {
        if (hasFeaturedCourse(focus)) return true
        if (!prefsLoaded) return false
        return dismissedDate != todayKey
    }

    /** 空状态卡（无当前课、无下一节课）才允许滑动隐藏。 */
    fun isDismissibleEmptyState(focus: HomeCourseFocus): Boolean = !hasFeaturedCourse(focus)
}
