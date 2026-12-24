package com.japt.pocket.v2.feature.leave

import com.japt.pocket.v2.data.bpm.BpmApproverOption
import com.japt.pocket.v2.data.bpm.BpmField
import com.japt.pocket.v2.data.bpm.BpmLeaveForm

/**
 * 未保存草稿判定（纯函数，便于 JVM 单测）。
 *
 * 规则：
 * 1. 表单尚未加载完成，或已明确提交成功（submitSuccessMessage 非空）时不算草稿：
 *    此时没有可丢失的待提交编辑，返回不应被拦截提示误伤。
 * 2. 其余状态（与当前处于哪个主 Tab 无关）只要备注非空、审批人相对初始审批人发生变化，
 *    或任一可编辑字段的当前值与初始值不同（包括把预填值清空），即视为存在未保存草稿。
 * 3. 提交中 / 提交结果待确认均不属于“提交成功”，保留提示，避免结果落地前丢失本地填写内容。
 */
internal object LeaveDraftPolicy {
    /**
     * 返回手势/返回按钮是否应弹出“放弃草稿”确认。
     *
     * [mainTab] 只是页面内的视图切换，不会清空 ViewModel 中保存的表单、审批人和备注；
     * 从「我的申请」Tab 离开同样可能丢失尚未提交的草稿，因此这里有意不按 Tab 放行。
     */
    @Suppress("UNUSED_PARAMETER")
    fun shouldInterceptBack(
        mainTab: Int,
        form: BpmLeaveForm?,
        fieldValues: Map<String, String>,
        selectedApprover: BpmApproverOption?,
        remark: String,
        submitSuccessMessage: String?,
    ): Boolean = hasUnsavedDraft(
        form = form,
        fieldValues = fieldValues,
        selectedApprover = selectedApprover,
        remark = remark,
        submitSuccessMessage = submitSuccessMessage,
    )

    fun hasUnsavedDraft(
        form: BpmLeaveForm?,
        fieldValues: Map<String, String>,
        selectedApprover: BpmApproverOption?,
        remark: String,
        submitSuccessMessage: String?,
    ): Boolean {
        if (form == null || !submitSuccessMessage.isNullOrBlank()) return false
        if (remark.isNotBlank()) return true
        if (!sameApprover(selectedApprover, form.approvers.firstOrNull())) return true
        return form.fields.any { field ->
            if (!field.isEditable) return@any false
            val baseline = baselineValueOf(form, field)
            val current = fieldValues[field.key] ?: baseline
            current != baseline
        }
    }

    /** 字段基线：优先服务端 initialValues，缺省回退到字段自身预填值。 */
    private fun baselineValueOf(form: BpmLeaveForm, field: BpmField): String =
        form.initialValues[field.key] ?: field.value

    /** 与审批人选中态及 applyForm 的保留规则一致：同一审批人由 nodeId + userId 标识。 */
    private fun sameApprover(a: BpmApproverOption?, b: BpmApproverOption?): Boolean {
        if (a == null || b == null) return a == null && b == null
        return a.nodeId == b.nodeId && a.userId == b.userId
    }
}
