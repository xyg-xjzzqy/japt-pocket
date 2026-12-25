package com.japt.pocket.v2.data.bpm

import com.japt.pocket.v2.core.config.SchoolConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

data class CachedLeaveForm(
    val value: BpmLeaveForm,
    val updatedAtMillis: Long,
)

/**
 * 学生请假与离校登记数据仓库：隔离底层 BPM / 移动学工 HTTP 客户端与加密缓存。
 * 表现层（feature.leave）只依赖本仓库，不直接接触 BpmClient。
 */
@Singleton
class LeaveRepository @Inject constructor(
    private val bpmClient: BpmClient,
) {
    fun observeCachedLeaveForm(): Flow<CachedLeaveForm?> =
        bpmClient.observeCachedLeaveForm().map { cached ->
            cached?.let { CachedLeaveForm(value = it.value, updatedAtMillis = it.updatedAtMillis) }
        }

    suspend fun loadLeaveForm(processId: String = SchoolConfig.BPM_LEAVE_PROCESS_ID): BpmLeaveForm =
        bpmClient.loadLeaveForm(processId = processId)

    suspend fun submitLeaveFormChecked(
        form: BpmLeaveForm,
        values: Map<String, String>,
        selectedApprover: BpmApproverOption? = null,
        remark: String = "",
    ): BpmLeaveSubmitResult = bpmClient.submitLeaveFormChecked(
        form = form,
        values = values,
        selectedApprover = selectedApprover,
        remark = remark,
    )
}
