package com.japt.pocket.v2.widgets

import android.content.Context
import android.content.Intent
import com.japt.pocket.v2.core.navigation.NotificationRoute

/**
 * 系统组件打开主应用的统一入口。
 *
 * 通过包管理器查询 launcher intent，而不是在 widgets 层 import MainActivity，
 * 避免平台适配器反向依赖 app 根入口，也让桌面组件与通知共用同一套回落逻辑。
 */
internal fun launchAppIntent(context: Context, targetRoute: String? = null): Intent {
    val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        ?: Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setPackage(context.packageName)
        }
    return launch.apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        if (!targetRoute.isNullOrBlank()) {
            putExtra(NotificationRoute.EXTRA_TARGET_ROUTE, targetRoute)
        }
    }
}
