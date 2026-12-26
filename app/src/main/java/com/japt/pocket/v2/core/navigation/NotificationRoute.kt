package com.japt.pocket.v2.core.navigation

/**
 * 通知栏点击直达路由常量：
 * 由 widgets/通知构造层写入 Intent Extra，MainActivity 读取后交由 AppNavHost 精准跳转，
 * 避免 widgets 层反向依赖 MainActivity 或 feature 层。
 */
object NotificationRoute {
    const val EXTRA_TARGET_ROUTE = "com.japt.pocket.v2.extra.TARGET_ROUTE"

    const val HOME = "home"
    const val SCHEDULE = "schedule"
    const val CAMPUS_CARD = "campus_card"
    const val COUNTDOWN = "countdown"
    const val MESSAGE_CENTER = "message_center"
    const val PARCEL = "parcel"
    const val LOGISTICS = "logistics"
    const val NOTICE = "notice"
    const val ELECTRICITY = "electricity"
    const val CAMPUS_CODE = "campus_code"
    const val CHAT = "chat"
    const val NOTIFICATION_SETTINGS = "notification_settings"

    fun resolve(raw: String?): AppDestination? = when (raw?.trim()) {
        HOME -> AppDestination.Home
        SCHEDULE -> AppDestination.Schedule
        CAMPUS_CARD -> AppDestination.CampusCard
        COUNTDOWN -> AppDestination.Countdown
        MESSAGE_CENTER -> AppDestination.MessageCenter
        PARCEL -> AppDestination.Parcel
        LOGISTICS -> AppDestination.Logistics()
        NOTICE -> AppDestination.Notice()
        ELECTRICITY -> AppDestination.Electricity
        CAMPUS_CODE -> AppDestination.CampusCode
        CHAT -> AppDestination.Chat
        NOTIFICATION_SETTINGS -> AppDestination.NotificationSettings
        else -> null
    }
}
