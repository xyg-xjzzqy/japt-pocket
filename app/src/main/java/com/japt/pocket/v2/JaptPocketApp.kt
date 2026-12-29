package com.japt.pocket.v2

import android.app.Application
import com.japt.pocket.v2.core.diagnostics.AppDiagnosticLog
import com.japt.pocket.v2.core.kernel.MicroKernel
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.widgets.CampusWidgetSync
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
    lateinit var tokenStore: Lazy<TokenStore>

    @Inject
    lateinit var kernel: Lazy<MicroKernel>

    @Inject
    lateinit var scheduleWidgetSync: Lazy<ScheduleWidgetSync>

    @Inject
    lateinit var campusWidgetSync: Lazy<CampusWidgetSync>

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        // 主线程零磁盘 I/O 与零网络/SSL/Room 初始化：日志、凭据预热、微内核与小组件全部后置到后台线程。
        appScope.launch(Dispatchers.IO) {
            runCatching {
                AppDiagnosticLog.initialize(this@JaptPocketApp)
                AppDiagnosticLog.info("App", "应用启动")
            }
            runCatching { tokenStore.get().prewarmAsync() }
        }
        appScope.launch {
            delay(STARTUP_BACKGROUND_WORK_DELAY_MS)
            // KernelProvidesModule 已在首次构建时自动 boot()，此处仅做首帧后预热。
            runCatching { kernel.get() }
            runCatching { ClassReminderNotifier.ensureChannel(this@JaptPocketApp) }
            val sync = runCatching { scheduleWidgetSync.get() }.getOrNull()
            if (sync != null) runCatching { sync.start(appScope) }
            val campusSync = runCatching { campusWidgetSync.get() }.getOrNull()
            if (campusSync != null) runCatching { campusSync.start(appScope) }
        }
    }

    private companion object {
        const val STARTUP_BACKGROUND_WORK_DELAY_MS = 1_200L
    }
}
