package com.japt.pocket.v2.feature.navigation

import com.japt.pocket.v2.domain.auth.AuthKind
import kotlinx.serialization.Serializable

/**
 * Navigation Compose 2.8 类型安全路由定义（100% 纯原生页面，零 WebView / 占位路由）。
 */
sealed interface AppDestination {

    // ── 4 个顶级底部导航 Tab（今日 / 课表 / 工具 / 我的） ──
    @Serializable
    data object Home : AppDestination

    @Serializable
    data object Schedule : AppDestination

    @Serializable
    data object Tools : AppDestination

    @Serializable
    data object Me : AppDestination

    // ── 双身份纯原生登录页 ──
    @Serializable
    data object CasLogin : AppDestination

    @Serializable
    data object ZfLogin : AppDestination

    // ── 纯原生 JSON 业务子页面 ──
    @Serializable
    data object ScheduleSettings : AppDestination

    @Serializable
    data object Grades : AppDestination

    @Serializable
    data object Academic : AppDestination

    @Serializable
    data object FreeRoom : AppDestination

    @Serializable
    data object CampusCard : AppDestination

    @Serializable
    data object Library : AppDestination

    @Serializable
    data class BookDetail(val recno: String) : AppDestination

    @Serializable
    data class Notice(val initialChannelId: String = "all") : AppDestination

    @Serializable
    data class NoticeDetail(val url: String, val title: String = "") : AppDestination

    @Serializable
    data object CampusGuide : AppDestination

    @Serializable
    data object Countdown : AppDestination

    @Serializable
    data class Leave(
        val initialTab: Int = 0,
        val processId: String = "",
        val title: String = "",
    ) : AppDestination

    // ── 校园小程序原生接入子页面（办事大厅 / 消息待办 / 后勤生活 / 团委志愿） ──
    @Serializable
    data object ServiceHall : AppDestination

    @Serializable
    data object MessageCenter : AppDestination

    @Serializable
    data class Logistics(val initialTab: Int = 0) : AppDestination

    @Serializable
    data object Volunteer : AppDestination

    // ── 宿舍生活纯原生子页面（完美校园电费 / 趣智热水 / 胖乖生活 / 共享超轻扫码） ──
    @Serializable
    data object Electricity : AppDestination

    @Serializable
    data object QzxyWater : AppDestination

    @Serializable
    data object QiekjLife : AppDestination

    @Serializable
    data class QrScan(
        val purpose: String = "generic",
        val title: String = "扫描设备二维码",
        val hint: String = "将设备二维码放入取景框内",
    ) : AppDestination

    // ── 应用设置与关于页 ──
    @Serializable
    data object Settings : AppDestination

    @Serializable
    data object About : AppDestination

    companion object {
        fun loginFor(kind: AuthKind): AppDestination = when (kind) {
            AuthKind.CAS -> CasLogin
            AuthKind.ZF -> ZfLogin
        }
    }
}
