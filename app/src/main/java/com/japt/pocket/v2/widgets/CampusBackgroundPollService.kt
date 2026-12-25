package com.japt.pocket.v2.widgets

import android.app.job.JobParameters
import android.app.job.JobService
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * 原生 Android JobService：每 30 分钟在网络满足策略时轻量执行一次低电量/审批/快递差分巡检。
 * 全程带 25 秒超时兜底，不常驻进程、不额外增加三方依赖体积。
 */
@AndroidEntryPoint
class CampusBackgroundPollService : JobService() {

    @Inject
    lateinit var coordinator: AndroidBackgroundPollCoordinator

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var runningJob: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        runningJob?.cancel()
        runningJob = serviceScope.launch {
            try {
                withTimeoutOrNull(POLL_TIMEOUT_MS) {
                    coordinator.runPollNow(manualTrigger = false)
                }
            } catch (_: Throwable) {
                // 后台巡检失败静默结束，等待下个周期，避免唤醒循环耗电。
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        runningJob?.cancel()
        runningJob = null
        return false
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val POLL_TIMEOUT_MS = 25_000L
    }
}
