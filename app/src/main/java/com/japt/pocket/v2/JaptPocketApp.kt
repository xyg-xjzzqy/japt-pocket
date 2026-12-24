package com.japt.pocket.v2

import android.app.Application
import com.japt.pocket.v2.core.diagnostics.AppDiagnosticLog
import com.japt.pocket.v2.core.kernel.MicroKernel
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.widgets.ClassReminderNotifier
import com.japt.pocket.v2.widgets.ScheduleWidgetSync
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class JaptPocketApp : Application() {

    @Inject
    lateinit var tokenStore: TokenStore

    @Inject
    lateinit var kernel: MicroKernel

    @Inject
    lateinit var scheduleWidgetSync: Lazy<ScheduleWidgetSync>

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        // Hilt 的微内核提供者已完成启动；此处幂等调用明确宿主对内核生命周期的所有权。
        kernel.boot()
        AppDiagnosticLog.initialize(this)
        AppDiagnosticLog.info("App", "应用启动")
        tokenStore.prewarmAsync()
        appScope.launch {
            // 首帧和首屏布局优先；通知渠道、小组件依赖图、偏好 XML 读取及 90 天提醒重建错峰执行。
            delay(STARTUP_BACKGROUND_WORK_DELAY_MS)
            runCatching { ClassReminderNotifier.ensureChannel(this@JaptPocketApp) }
            val sync = runCatching { scheduleWidgetSync.get() }.getOrNull() ?: return@launch
            runCatching { sync.start(appScope) }
        }
    }

    private companion object {
        const val STARTUP_BACKGROUND_WORK_DELAY_MS = 1_200L
    }
}
