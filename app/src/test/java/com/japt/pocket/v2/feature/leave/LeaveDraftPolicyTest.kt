package com.japt.pocket.v2.feature.leave

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.data.bpm.BpmApproverOption
import com.japt.pocket.v2.data.bpm.BpmField
import com.japt.pocket.v2.data.bpm.BpmFieldKind
import com.japt.pocket.v2.data.bpm.BpmLeaveForm
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 未保存草稿判定的 JVM 回归测试。
 */
class LeaveDraftPolicyTest {
    private val teacherLi = BpmApproverOption(
        nodeId = "node-1",
        nodeName = "辅导员审批",
        userId = "u-1",
        userName = "李老师",
    )
    private val teacherWang = BpmApproverOption(
        nodeId = "node-1",
        nodeName = "辅导员审批",
        userId = "u-2",
        userName = "王老师",
    )

    private fun prefilledForm(): BpmLeaveForm = BpmLeaveForm(
        processId = SchoolConfig.BPM_LEAVE_PROCESS_ID,
        docUnid = "doc-draft",
        fields = listOf(
            BpmField(key = "reason", label = "请假事由", kind = BpmFieldKind.TEXT, value = "回家就医", required = true),
            BpmField(key = "startTime", label = "开始时间", kind = BpmFieldKind.DATETIME, value = "2026-12-22 08:00", required = true),
            BpmField(key = "endTime", label = "结束时间", kind = BpmFieldKind.DATETIME, value = "2026-12-23 08:00", required = true),
            BpmField(key = "leaveDays", label = "请假天数", kind = BpmFieldKind.NUMBER, value = "1"),
            BpmField(key = "applicant", label = "申请人", kind = BpmFieldKind.READONLY, value = "张三"),
        ),
        initialValues = mapOf(
            "reason" to "回家就医",
            "startTime" to "2026-12-22 08:00",
            "endTime" to "2026-12-23 08:00",
            "leaveDays" to "1",
            "applicant" to "张三",
        ),
        approvers = listOf(teacherLi, teacherWang),
    )

    private fun baselineValues(): Map<String, String> = mapOf(
        "reason" to "回家就医",
        "startTime" to "2026-12-22 08:00",
        "endTime" to "2026-12-23 08:00",
        "leaveDays" to "1",
        "applicant" to "张三",
    )

    private fun draft(
        form: BpmLeaveForm? = prefilledForm(),
        values: Map<String, String> = baselineValues(),
        approver: BpmApproverOption? = teacherLi,
        remark: String = "",
        successMessage: String? = null,
    ): Boolean = LeaveDraftPolicy.hasUnsavedDraft(
        form = form,
        fieldValues = values,
        selectedApprover = approver,
        remark = remark,
        submitSuccessMessage = successMessage,
    )

    @Test
    fun initialPrefilledState_hasNoDraft() {
        assertFalse(draft())
        // 初始 state.fieldValues 可以缺省：缺省时回退到基线，同样不算草稿。
        assertFalse(draft(values = emptyMap()))
    }

    @Test
    fun clearingPrefilledField_isUnsavedDraft() {
        assertTrue(draft(values = baselineValues() + ("reason" to "")))
        // 数值/日期类预填字段被清空同样必须提示。
        assertTrue(draft(values = baselineValues() + ("leaveDays" to "")))
        assertTrue(draft(values = baselineValues() + ("startTime" to "")))
    }

    @Test
    fun editingField_isUnsavedDraft_andRestoringToBaselineClearsIt() {
        assertTrue(draft(values = baselineValues() + ("reason" to "发烧就医")))
        assertFalse(draft(values = baselineValues() + ("reason" to "回家就医")))
    }

    @Test
    fun changingOnlyApprover_isUnsavedDraft() {
        assertTrue(draft(approver = teacherWang))
        // 选回初始审批人后不再算草稿。
        assertFalse(draft(approver = teacherLi))
    }

    @Test
    fun approverIdentity_matchesSelectionRuleAndIgnoresDisplayMetadata() {
        val renamedInitial = teacherLi.copy(userName = "李老师（新）")
        val form = prefilledForm().copy(approvers = listOf(renamedInitial, teacherWang))
        // 与选中态/applyForm 一致：同一审批人按 nodeId + userId 判定，展示名变化不产生假草稿。
        assertFalse(draft(form = form, approver = teacherLi))
        assertTrue(draft(form = form, approver = teacherWang))
    }

    @Test
    fun remarkOnly_isUnsavedDraft_butBlankRemarkIsNot() {
        assertTrue(draft(remark = "请老师尽快审批"))
        assertFalse(draft(remark = "   "))
    }

    @Test
    fun readOnlyFieldDifference_isNotCountedAsDraft() {
        assertFalse(draft(values = baselineValues() + ("applicant" to "李四")))
    }

    @Test
    fun baseline_prefersInitialValues_andFallsBackToFieldValue() {
        val form = prefilledForm().copy(
            fields = prefilledForm().fields.map { if (it.key == "reason") it.copy(value = "字段默认值") else it },
            initialValues = prefilledForm().initialValues + ("reason" to "初始预填"),
        )
        // initialValues 优先：等于初始预填不算草稿，改成字段默认值算差异。
        assertFalse(draft(form = form, values = baselineValues() + ("reason" to "初始预填")))
        assertTrue(draft(form = form, values = baselineValues() + ("reason" to "字段默认值")))

        // initialValues 缺省时回退到字段自身 value。
        val fallbackForm = prefilledForm().copy(
            fields = prefilledForm().fields.map { if (it.key == "reason") it.copy(value = "字段默认值") else it },
            initialValues = prefilledForm().initialValues - "reason",
        )
        assertFalse(draft(form = fallbackForm, values = baselineValues() + ("reason" to "字段默认值")))
        assertTrue(draft(form = fallbackForm, values = baselineValues() + ("reason" to "初始预填")))
    }

    @Test
    fun secondTab_withDraft_stillInterceptsBack() {
        val form = prefilledForm()
        fun intercept(tab: Int, values: Map<String, String> = baselineValues(), approver: BpmApproverOption? = teacherLi, remark: String = "") =
            LeaveDraftPolicy.shouldInterceptBack(
                mainTab = tab,
                form = form,
                fieldValues = values,
                selectedApprover = approver,
                remark = remark,
                submitSuccessMessage = null,
            )

        // 清空预填、仅改审批人、仅写备注：在「我的申请」Tab 离开都要拦截。
        assertTrue(intercept(1, values = baselineValues() + ("reason" to "")))
        assertTrue(intercept(1, approver = teacherWang))
        assertTrue(intercept(1, remark = "补充说明"))
        // 两个 Tab 的判定一致；无草稿时都不误拦。
        assertTrue(intercept(0, values = baselineValues() + ("reason" to "")))
        assertFalse(intercept(1))
        assertFalse(intercept(0))
    }

    @Test
    fun submitSuccess_suppressesPromptOnBothTabs() {
        val editedValues = baselineValues() + ("reason" to "发烧就医")
        assertTrue(draft(values = editedValues, approver = teacherWang, remark = "请尽快审批"))

        assertFalse(
            draft(
                values = editedValues,
                approver = teacherWang,
                remark = "请尽快审批",
                successMessage = "申请已提交",
            ),
        )
        val form = prefilledForm()
        for (tab in listOf(0, 1)) {
            assertFalse(
                LeaveDraftPolicy.shouldInterceptBack(
                    mainTab = tab,
                    form = form,
                    fieldValues = editedValues,
                    selectedApprover = teacherWang,
                    remark = "请尽快审批",
                    submitSuccessMessage = "申请已提交",
                ),
            )
        }
    }

    @Test
    fun noSuccessMessage_keepsPrompt_evenWithBlankOrFailedSubmission() {
        val editedValues = baselineValues() + ("reason" to "发烧就医")
        // 提交失败、提交中、结果待确认都不会写入 submitSuccessMessage，草稿提示必须保留。
        assertTrue(draft(values = editedValues, successMessage = null))
        assertTrue(draft(values = editedValues, successMessage = ""))
    }

    @Test
    fun noForm_neverInterceptsBack() {
        assertFalse(draft(form = null, values = baselineValues() + ("reason" to "发烧就医"), remark = "草稿"))
        assertFalse(
            LeaveDraftPolicy.shouldInterceptBack(
                mainTab = 1,
                form = null,
                fieldValues = emptyMap(),
                selectedApprover = null,
                remark = "",
                submitSuccessMessage = null,
            ),
        )
    }
}
