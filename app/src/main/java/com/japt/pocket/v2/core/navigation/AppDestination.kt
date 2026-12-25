package com.japt.pocket.v2.core.navigation

import kotlinx.serialization.Serializable

/**
 * Navigation Compose 2.8 类型安全路由定义（校园核心业务 100% 原生页面，无占位路由；第三方快递登录按需使用隔离 WebView 授权宿主）。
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

    /** 吉职码：基于新开普虚拟校园卡（ecardh5 HB_2DCode）的纯原生动态校园码。 */
    @Serializable
    data object CampusCode : AppDestination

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

    /** 校园聊天：服务端审批通过并完成本机登录后才显示工具入口。 */
    @Serializable
    data object Chat : AppDestination

    /** 聊天头像与昵称的统一设置页。 */
    @Serializable
    data object ChatProfileSettings : AppDestination

    /** 12306 实时列车时刻与余票查询。 */
    @Serializable
    data object TrainTickets : AppDestination

    /** 城市公交线路与站序查询。 */
    @Serializable
    data object BusQuery : AppDestination

    /** 闪开充电：附近电动车充电站、实时空闲插座与充电状态只读查询。 */
    @Serializable
    data object Charging : AppDestination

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

    /** 个人快递取件：拼多多 / 淘宝 / 京东 / 顺丰（独立账号，不混用校园会话）。 */
    @Serializable
    data object Parcel : AppDestination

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
    data object NotificationSettings : AppDestination

    @Serializable
    data object PrivacySecurity : AppDestination

    /** 统一账号中心：集中展示校园及各生活服务账号的连接状态与快捷入口。 */
    @Serializable
    data object AccountCenter : AppDestination

    @Serializable
    data object About : AppDestination

    /** 赞助支持：微信 / 支付宝双面收款码卡片。 */
    @Serializable
    data object Sponsor : AppDestination

}
