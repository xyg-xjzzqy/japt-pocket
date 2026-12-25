package com.japt.pocket.v2.domain.auth

/**
 * 账号边界清理端口：CAS 换号或退出时触发本机侧清理（如桌面小组件快照、课程提醒闹钟等）。
 * 认证层只依赖此领域端口，不反向耦合平台小组件包；具体适配器在 DI 装配根接入。
 */
interface AccountChangeGuard {
    fun clearForAccountChange()

    companion object {
        /** 纯 JVM 单测构造 AuthSessionController 时的默认空实现。 */
        val NoOp: AccountChangeGuard = object : AccountChangeGuard {
            override fun clearForAccountChange() = Unit
        }
    }
}
