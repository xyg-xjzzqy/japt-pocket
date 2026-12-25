package com.japt.pocket.v2.data.widget

import com.japt.pocket.v2.domain.auth.AccountChangeGuard

/**
 * 粗粒度账号边界：CAS 换号或退出时清除所有仅属于本机当前登录账号的桌面数据。
 * 继承领域端口 [AccountChangeGuard]，Android 持久化、AlarmManager 与 AppWidget 刷新在平台层装配。
 */
interface WidgetAccountGuard : AccountChangeGuard {
    companion object {
        /** 纯 JVM 单测时的默认空实现。 */
        val NoOp: WidgetAccountGuard = object : WidgetAccountGuard {
            override fun clearForAccountChange() = Unit
        }
    }
}

/** 进程内锁；快照、提醒票据和账号代次都必须在同一把锁下替换。 */
object WidgetSessionState {
    private val lock = Any()

    fun <T> withLock(block: () -> T): T = synchronized(lock) { block() }
}

/** 提醒票据编码为 `requestCode|generation|courseId|startMs`，让迟到广播无法跨账号消费。 */
object WidgetReminderTicket {
    fun encode(requestCode: Int, generation: Long, courseId: Long, startMs: Long): String =
        "$requestCode|$generation|$courseId|$startMs"

    fun matches(raw: String, requestCode: Int, generation: Long, courseId: Long, startMs: Long): Boolean =
        raw == encode(requestCode, generation, courseId, startMs)
}
