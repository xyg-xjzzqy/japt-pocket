package com.japt.pocket.v2.feature.leave

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.bpm.BpmApproverOption
import com.japt.pocket.v2.data.bpm.BpmClient
import com.japt.pocket.v2.data.bpm.LeaveRepository
import com.japt.pocket.v2.data.bpm.BpmField
import com.japt.pocket.v2.data.bpm.BpmFieldKind
import com.japt.pocket.v2.data.bpm.BpmLeaveSubmitResult
import com.japt.pocket.v2.data.bpm.BpmLeaveForm
import com.japt.pocket.v2.data.bpm.BpmSubmitOutcome
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.portal.AffairTab
import com.japt.pocket.v2.data.portal.PortalAffairItem
import com.japt.pocket.v2.data.portal.PortalAffairRepository
import com.japt.pocket.v2.data.portal.PortalAffairSnapshot
import com.japt.pocket.v2.data.portal.PortalFlowStep
import com.japt.pocket.v2.domain.auth.AuthKind
import androidx.lifecycle.viewModelScope
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * LeaveViewModel 纯 JVM 回归测试（不访问网络/不触发登录）：
 * 1. 提交成功后旧表单立即失去可提交资格，刷新失败只能重试加载，旧缓存不得把表单带回来；
 * 2. 审批轨迹加载失败可重试，只有成功的空列表才进入空态缓存，取消不写错误态；
 * 3. 起止时间倒置/相同会清空自动回填天数并阻止提交。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LeaveViewModelSafetyTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var auth: AuthSessionController
    private lateinit var bpm: BpmClient
    private lateinit var affairs: PortalAffairRepository
    private lateinit var connectedKinds: MutableStateFlow<Set<AuthKind>>
    private lateinit var casVersion: MutableStateFlow<Long>
    private lateinit var accountEpoch: MutableStateFlow<Long>
    private lateinit var cachedForm: MutableStateFlow<CachedSnapshot<BpmLeaveForm>?>
    private lateinit var cachedAffairs: MutableStateFlow<CachedSnapshot<PortalAffairSnapshot>?>
    private var vm: LeaveViewModel? = null

    private var loadCount = 0
    private var reloadGate: CompletableDeferred<Unit>? = null
    private var reloadError: Throwable? = null

    private val teacherLi = BpmApproverOption(nodeId = "node-1", nodeName = "辅导员审批", userId = "u-1", userName = "李老师")
    private val teacherWang = BpmApproverOption(nodeId = "node-1", nodeName = "辅导员审批", userId = "u-2", userName = "王老师")
    private var freshForm: BpmLeaveForm = baseForm()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        auth = mockk(relaxed = true)
        bpm = mockk(relaxed = true)
        affairs = mockk(relaxed = true)
        connectedKinds = MutableStateFlow(setOf(AuthKind.CAS))
        casVersion = MutableStateFlow(1L)
        accountEpoch = MutableStateFlow(0L)
        cachedForm = MutableStateFlow(null)
        cachedAffairs = MutableStateFlow(null)
        every { auth.connectedKinds } returns connectedKinds
        every { auth.casSessionVersion } returns casVersion
        every { auth.casAccountEpoch } returns accountEpoch
        every { auth.currentCasAccountEpoch() } answers { accountEpoch.value }
        every { auth.isConnected(any()) } answers { firstArg<AuthKind>() in connectedKinds.value }
        every { bpm.observeCachedLeaveForm() } returns cachedForm
        every { affairs.observe(any()) } returns cachedAffairs
        coEvery { affairs.refresh(any()) } returns emptyList()
    }

    @After
    fun tearDown() {
        vm?.viewModelScope?.cancel()
        vm = null
        Dispatchers.resetMain()
    }

    private fun baseForm(): BpmLeaveForm = BpmLeaveForm(
        processId = SchoolConfig.BPM_LEAVE_PROCESS_ID,
        docUnid = "doc-1",
        fields = listOf(
            BpmField(key = "reason", label = "请假事由", kind = BpmFieldKind.TEXT, required = true),
            BpmField(key = "startTime", label = "开始时间", kind = BpmFieldKind.DATETIME, required = true),
            BpmField(key = "endTime", label = "结束时间", kind = BpmFieldKind.DATETIME, required = true),
            BpmField(key = "leaveDays", label = "请假天数", kind = BpmFieldKind.NUMBER),
        ),
        approvers = listOf(teacherLi, teacherWang),
    )

    private fun dateOnlyForm(): BpmLeaveForm = BpmLeaveForm(
        processId = SchoolConfig.BPM_LEAVE_PROCESS_ID,
        docUnid = "doc-date-only",
        fields = listOf(
            BpmField(key = "reason", label = "请假事由", kind = BpmFieldKind.TEXT, required = true),
            BpmField(key = "startDate", label = "开始日期", kind = BpmFieldKind.DATE, required = true),
            BpmField(key = "endDate", label = "结束日期", kind = BpmFieldKind.DATE, required = true),
            BpmField(key = "leaveDays", label = "请假天数", kind = BpmFieldKind.NUMBER),
        ),
        approvers = listOf(teacherLi),
    )

    /** 第 1 次加载返回 [first]；之后按闸门/异常/新表单返回，用于模拟「提交成功后刷新」。 */
    private fun stubLoads(first: BpmLeaveForm, fresh: BpmLeaveForm = first) {
        loadCount = 0
        reloadGate = null
        reloadError = null
        freshForm = fresh
        coEvery { bpm.loadLeaveForm(any()) } coAnswers {
            loadCount++
            if (loadCount == 1) {
                first
            } else {
                reloadGate?.await()
                reloadError?.let { throw it }
                freshForm
            }
        }
    }

    private fun newVm(): LeaveViewModel = LeaveViewModel(auth, LeaveRepository(bpm), affairs).also { vm = it }

    // ---------- 1. 提交成功后的复位 ----------

    @Test
    fun resetAfterSuccess_clearsSubmittedStateImmediately_andFailedReloadCanOnlyRetry() = runTest(dispatcher) {
        val old = baseForm().copy(docUnid = "doc-old")
        val fresh = baseForm().copy(docUnid = "doc-new")
        stubLoads(old, fresh)
        coEvery { bpm.submitLeaveFormChecked(any(), any(), any(), any()) } returns BpmLeaveSubmitResult(BpmSubmitOutcome.SUCCESS, "已提交")
        val viewModel = newVm()
        runCurrent()
        advanceUntilIdle()
        assertEquals("doc-old", viewModel.state.value.form?.docUnid)

        viewModel.updateField("reason", "发烧就医")
        viewModel.updateField("startTime", "2026-12-22 08:00")
        viewModel.updateField("endTime", "2026-12-23 08:00")
        viewModel.selectApprover(teacherWang)
        viewModel.updateRemark("请老师尽快审批")
        viewModel.updateField("leaveDays", "")
        viewModel.submit { }
        runCurrent()
        assertEquals("已提交", viewModel.state.value.submitSuccessMessage)
        assertEquals("doc-old", viewModel.state.value.form?.docUnid)
        assertEquals(teacherWang, viewModel.state.value.selectedApprover)

        reloadError = AppError.Server(500, "服务繁忙")
        viewModel.resetAfterSuccess()

        // 复位调用返回时（刷新协程尚未执行）旧表单已不可提交。
        val reset = viewModel.state.value
        assertNull(reset.form)
        assertEquals(0L, reset.updatedAtMillis)
        assertTrue(reset.fieldValues.isEmpty())
        assertNull(reset.selectedApprover)
        assertEquals("", reset.remark)
        assertTrue(reset.validationErrors.isEmpty())
        assertFalse(reset.submitting)
        assertNull(reset.submitSuccessMessage)
        assertNull(reset.error)
        assertTrue(reset.loading)

        runCurrent()
        val failed = viewModel.state.value
        assertNull(failed.form)
        assertFalse(failed.loading)
        assertTrue(failed.error.orEmpty().contains("学校服务返回错误"))
        assertNull(failed.submitSuccessMessage)
        assertFalse(failed.requiresLogin)
        assertTrue(failed.fieldValues.isEmpty())
        assertNull(failed.selectedApprover)

        // 迟到的旧缓存（即使时间戳更新）不得把刚提交的旧表单带回可提交状态。
        cachedForm.value = CachedSnapshot(old.copy(docUnid = "doc-stale-cache"), System.currentTimeMillis() + 5_000)
        runCurrent()
        assertNull(viewModel.state.value.form)
        assertFalse(viewModel.state.value.loading)

        // 表单为空时提交是 no-op，不会二次调用提交接口。
        viewModel.submit { }
        runCurrent()
        coVerify(exactly = 1) { bpm.submitLeaveFormChecked(any(), any(), any(), any()) }

        // 重试拉取成功后才恢复为服务端返回的新表单。
        reloadError = null
        val retryJob = viewModel.loadForm()
        assertNotNull(retryJob)
        advanceUntilIdle()
        val reloaded = viewModel.state.value
        assertEquals("doc-new", reloaded.form?.docUnid)
        assertFalse(reloaded.loading)
        assertNull(reloaded.error)
        assertNull(reloaded.submitSuccessMessage)
        assertEquals(teacherLi, reloaded.selectedApprover)
        assertTrue(reloaded.fieldValues.isEmpty())
        assertEquals(3, loadCount)

        // 成功加载后时间戳较早的缓存仍不能覆盖新表单；期间用户填写的内容也保留。
        viewModel.updateField("reason", "重新填写")
        cachedForm.value = CachedSnapshot(old.copy(docUnid = "doc-stale-after-retry"), System.currentTimeMillis() - 60_000)
        runCurrent()
        assertEquals("doc-new", viewModel.state.value.form?.docUnid)
        assertEquals("重新填写", viewModel.state.value.fieldValues["reason"])
    }

    @Test
    fun resetAfterSuccess_whileLoggedOut_doesNotStayInLoadingState() = runTest(dispatcher) {
        stubLoads(baseForm())
        coEvery { bpm.submitLeaveFormChecked(any(), any(), any(), any()) } returns BpmLeaveSubmitResult(BpmSubmitOutcome.SUCCESS, "已提交")
        val viewModel = newVm()
        runCurrent()
        advanceUntilIdle()
        viewModel.updateField("reason", "发烧就医")
        viewModel.updateField("startTime", "2026-12-22 08:00")
        viewModel.updateField("endTime", "2026-12-23 08:00")
        viewModel.submit { }
        runCurrent()
        assertEquals("已提交", viewModel.state.value.submitSuccessMessage)

        connectedKinds.value = emptySet()
        runCurrent()
        viewModel.resetAfterSuccess()
        runCurrent()

        val state = viewModel.state.value
        assertNull(state.form)
        assertFalse(state.loading)
        assertNull(state.submitSuccessMessage)
        assertFalse(state.casConnected)
        assertEquals(1, loadCount) // 只有初始化加载，不再发起新请求
        assertTrue(viewModel.state.value.requiresLogin)
    }

    // ---------- 2. 审批轨迹加载失败/取消/成功 ----------

    @Test
    fun loadFlowRecord_failureIsRetryable_andOnlySuccessfulEmptyListIsCachedAsEmpty() = runTest(dispatcher) {
        stubLoads(baseForm())
        val viewModel = newVm()
        runCurrent()
        advanceUntilIdle()
        val item = PortalAffairItem(id = "affair-1", title = "请假申请", tab = AffairTab.APPLY)
        coEvery { affairs.fetchFlowRecord(item) } coAnswers { throw AppError.Server(500, "轨迹服务异常") }

        viewModel.loadFlowRecord(item)
        runCurrent()
        val failed = viewModel.state.value
        assertTrue(failed.loadingFlowIds.isEmpty())
        assertFalse("affair-1" in failed.emptyFlowIds)
        assertTrue(failed.flowStepsByItemId.isEmpty())
        val message = failed.flowErrorsByItemId["affair-1"]
        assertNotNull(message)
        assertTrue(message.orEmpty().contains("学校服务返回错误"))

        // 失败不是终态：再次展开/重试会重新请求，服务端明确返回空列表才缓存空态。
        coEvery { affairs.fetchFlowRecord(item) } returns emptyList()
        viewModel.loadFlowRecord(item)
        runCurrent()
        val empty = viewModel.state.value
        assertTrue(empty.loadingFlowIds.isEmpty())
        assertTrue("affair-1" in empty.emptyFlowIds)
        assertNull(empty.flowErrorsByItemId["affair-1"])
        assertTrue(empty.flowStepsByItemId.isEmpty())
        coVerify(exactly = 2) { affairs.fetchFlowRecord(item) }

        // 成功空态已缓存，重复展开不再打接口。
        viewModel.loadFlowRecord(item)
        runCurrent()
        coVerify(exactly = 2) { affairs.fetchFlowRecord(item) }
    }

    @Test
    fun loadFlowRecord_successCachesSteps_andSkipsDuplicateRequest() = runTest(dispatcher) {
        stubLoads(baseForm())
        val viewModel = newVm()
        runCurrent()
        advanceUntilIdle()
        val item = PortalAffairItem(id = "affair-2", title = "请假申请", tab = AffairTab.APPLY)
        val steps = listOf(
            PortalFlowStep(nodeName = "辅导员审批", operator = "李老师", action = "通过", timeText = "2026-12-22 10:00", comment = "同意"),
            PortalFlowStep(nodeName = "学院审批", operator = "王老师", action = "待处理"),
        )
        coEvery { affairs.fetchFlowRecord(item) } returns steps

        viewModel.loadFlowRecord(item)
        runCurrent()
        val ok = viewModel.state.value
        assertTrue(ok.loadingFlowIds.isEmpty())
        assertFalse("affair-2" in ok.emptyFlowIds)
        assertNull(ok.flowErrorsByItemId["affair-2"])
        assertEquals(steps, ok.flowStepsByItemId["affair-2"])

        viewModel.loadFlowRecord(item)
        runCurrent()
        coVerify(exactly = 1) { affairs.fetchFlowRecord(item) }
    }

    @Test
    fun loadFlowRecord_cancellation_clearsLoadingWithoutCachingEmptyOrError() = runTest(dispatcher) {
        stubLoads(baseForm())
        val viewModel = newVm()
        runCurrent()
        advanceUntilIdle()
        val item = PortalAffairItem(id = "affair-3", title = "请假申请", tab = AffairTab.APPLY)
        coEvery { affairs.fetchFlowRecord(item) } coAnswers { throw CancellationException("页面销毁/请求被取消") }

        viewModel.loadFlowRecord(item)
        runCurrent()
        val state = viewModel.state.value
        assertTrue(state.loadingFlowIds.isEmpty())
        assertFalse("affair-3" in state.emptyFlowIds)
        assertNull(state.flowErrorsByItemId["affair-3"])
        assertTrue(state.flowStepsByItemId.isEmpty())
    }

    // ---------- 3. 起止时间与自动天数 ----------

    @Test
    fun reversedDateTime_clearsAutoFilledDays_andBlocksSubmitUntilFixed() = runTest(dispatcher) {
        stubLoads(baseForm())
        coEvery { bpm.submitLeaveFormChecked(any(), any(), any(), any()) } returns BpmLeaveSubmitResult(BpmSubmitOutcome.SUCCESS, "已提交")
        val viewModel = newVm()
        runCurrent()
        advanceUntilIdle()
        viewModel.updateField("reason", "发烧就医")
        viewModel.updateField("startTime", "2026-12-22 08:00")
        viewModel.updateField("endTime", "2026-12-23 08:00")
        assertEquals("1", viewModel.state.value.fieldValues["leaveDays"])
        assertNull(leaveDateRangeIssue(viewModel.state.value.form!!, viewModel.state.value.fieldValues))

        // 开始时间改到结束时间之后：旧的「1 天」必须立即清空，不能用过期天数继续提交。
        viewModel.updateField("startTime", "2026-12-24 08:00")
        assertEquals("", viewModel.state.value.fieldValues["leaveDays"])
        val issue = leaveDateRangeIssue(viewModel.state.value.form!!, viewModel.state.value.fieldValues)
        assertNotNull(issue)

        val validationCalls = mutableListOf<List<String>>()
        viewModel.submit { validationCalls += it }
        runCurrent()
        coVerify(exactly = 0) { bpm.submitLeaveFormChecked(any(), any(), any(), any()) }
        assertEquals("", viewModel.state.value.fieldValues["leaveDays"])
        assertNull(viewModel.state.value.submitSuccessMessage)
        assertTrue(viewModel.state.value.error.orEmpty().contains("结束时间必须晚于开始时间"))
        assertTrue(validationCalls.isEmpty())

        // 修正为合法范围后重新回填并允许提交。
        viewModel.updateField("endTime", "2026-12-25 08:00")
        assertEquals("1", viewModel.state.value.fieldValues["leaveDays"])
        assertNull(leaveDateRangeIssue(viewModel.state.value.form!!, viewModel.state.value.fieldValues))
        viewModel.submit { }
        runCurrent()
        coVerify(exactly = 1) { bpm.submitLeaveFormChecked(any(), any(), any(), any()) }
        assertEquals("已提交", viewModel.state.value.submitSuccessMessage)
    }

    @Test
    fun equalStartAndEndDateTime_clearsDays_andBlocksSubmit() = runTest(dispatcher) {
        stubLoads(baseForm())
        coEvery { bpm.submitLeaveFormChecked(any(), any(), any(), any()) } returns BpmLeaveSubmitResult(BpmSubmitOutcome.SUCCESS, "已提交")
        val viewModel = newVm()
        runCurrent()
        advanceUntilIdle()
        viewModel.updateField("reason", "发烧就医")
        viewModel.updateField("startTime", "2026-12-22 08:00")
        viewModel.updateField("endTime", "2026-12-22 12:00")
        assertEquals("0.5", viewModel.state.value.fieldValues["leaveDays"])

        viewModel.updateField("endTime", "2026-12-22 08:00")
        assertEquals("", viewModel.state.value.fieldValues["leaveDays"])
        assertNotNull(leaveDateRangeIssue(viewModel.state.value.form!!, viewModel.state.value.fieldValues))

        viewModel.submit { }
        runCurrent()
        coVerify(exactly = 0) { bpm.submitLeaveFormChecked(any(), any(), any(), any()) }
        assertNull(viewModel.state.value.submitSuccessMessage)
        assertTrue(viewModel.state.value.error.orEmpty().contains("结束时间必须晚于开始时间"))
        assertEquals("", viewModel.state.value.fieldValues["leaveDays"])
    }

    @Test
    fun dateOnly_sameDay_staysOneDayAndIsSubmittable_reversedDayIsBlocked() = runTest(dispatcher) {
        stubLoads(dateOnlyForm())
        coEvery { bpm.submitLeaveFormChecked(any(), any(), any(), any()) } returns BpmLeaveSubmitResult(BpmSubmitOutcome.SUCCESS, "已提交")
        val viewModel = newVm()
        runCurrent()
        advanceUntilIdle()
        viewModel.updateField("reason", "参加比赛")
        viewModel.updateField("startDate", "2026-12-23")
        viewModel.updateField("endDate", "2026-12-23")
        // 纯日期同一天是合法的 1 天，不应被带时刻的「结束必须晚于开始」误伤。
        assertEquals("1", viewModel.state.value.fieldValues["leaveDays"])
        val form = viewModel.state.value.form!!
        assertNull(leaveDateRangeIssue(form, viewModel.state.value.fieldValues))

        // 倒置日期：清天数并阻断；此时尚未提交，接口不应被调用。
        viewModel.updateField("startDate", "2026-12-24")
        assertEquals("", viewModel.state.value.fieldValues["leaveDays"])
        assertNotNull(leaveDateRangeIssue(form, viewModel.state.value.fieldValues))
        viewModel.submit { }
        runCurrent()
        coVerify(exactly = 0) { bpm.submitLeaveFormChecked(any(), any(), any(), any()) }
        assertNull(viewModel.state.value.submitSuccessMessage)

        // 改回同一天后允许正常提交。
        viewModel.updateField("endDate", "2026-12-24")
        assertEquals("1", viewModel.state.value.fieldValues["leaveDays"])
        viewModel.submit { }
        runCurrent()
        coVerify(exactly = 1) { bpm.submitLeaveFormChecked(any(), any(), any(), any()) }
        assertEquals("已提交", viewModel.state.value.submitSuccessMessage)
    }

    // ---------- 4. CAS 账号代次：退出/换号时作废在途 IO ----------

    @Test
    fun accountEpochChangeDuringLoad_dropsOldForm_andOnlyAcceptsNewAccountForm() = runTest(dispatcher) {
        val oldGate = CompletableDeferred<BpmLeaveForm>()
        val newGate = CompletableDeferred<BpmLeaveForm>()
        var loadCalls = 0
        coEvery { bpm.loadLeaveForm(any()) } coAnswers {
            loadCalls++
            if (loadCalls == 1) oldGate.await() else newGate.await()
        }
        val viewModel = newVm()
        advanceUntilIdle()
        assertTrue(viewModel.state.value.loading)
        assertEquals(1, loadCalls)

        // 换号：会话版本和账号代次一起递增，新账号立即开始自己的加载（同样先挂起）。
        accountEpoch.value = 1L
        casVersion.value = 2L
        runCurrent()
        assertEquals(2, loadCalls)
        assertNull(viewModel.state.value.form)
        assertTrue(viewModel.state.value.loading)

        // 旧账号 IO 迟到/恢复执行：既不能回填旧表单，也不能结束新账号的 loading。
        oldGate.complete(baseForm().copy(docUnid = "old-account-form"))
        runCurrent()
        val afterOld = viewModel.state.value
        assertNull(afterOld.form)
        assertTrue(afterOld.loading)
        assertTrue(afterOld.fieldValues.isEmpty())
        assertNull(afterOld.error)

        newGate.complete(baseForm().copy(docUnid = "new-account-form"))
        runCurrent()
        val afterNew = viewModel.state.value
        assertEquals("new-account-form", afterNew.form?.docUnid)
        assertFalse(afterNew.loading)
        assertNull(afterNew.error)
    }

    @Test
    fun accountEpochChangeDuringSubmit_cancelsOldSubmit_andOldResultCannotTouchNewAccount() = runTest(dispatcher) {
        val oldLoad = baseForm().copy(docUnid = "old-account")
        val newLoad = baseForm().copy(docUnid = "new-account")
        val newLoadGate = CompletableDeferred<Unit>()
        var loadCalls = 0
        coEvery { bpm.loadLeaveForm(any()) } coAnswers {
            loadCalls++
            if (loadCalls == 1) oldLoad else {
                newLoadGate.await()
                newLoad
            }
        }
        val submitGate = CompletableDeferred<BpmLeaveSubmitResult>()
        coEvery { bpm.submitLeaveFormChecked(any(), any(), any(), any()) } coAnswers { submitGate.await() }
        val viewModel = newVm()
        advanceUntilIdle()
        assertEquals("old-account", viewModel.state.value.form?.docUnid)

        // 先制造校验态，再补齐合法草稿；换号必须把所有可见状态一起清空。
        viewModel.submit { }
        assertTrue(viewModel.state.value.validationErrors.isNotEmpty())
        viewModel.updateField("reason", "旧账号发烧就医")
        viewModel.updateField("startTime", "2026-12-22 08:00")
        viewModel.updateField("endTime", "2026-12-23 08:00")
        viewModel.selectApprover(teacherWang)
        viewModel.updateRemark("旧账号备注")
        assertTrue(viewModel.state.value.validationErrors.isEmpty())
        viewModel.submit { }
        runCurrent()
        assertTrue(viewModel.state.value.submitting)

        accountEpoch.value = 1L
        casVersion.value = 2L
        runCurrent()
        val cleared = viewModel.state.value
        assertNull(cleared.form)
        assertTrue(cleared.fieldValues.isEmpty())
        assertNull(cleared.selectedApprover)
        assertEquals("", cleared.remark)
        assertTrue(cleared.validationErrors.isEmpty())
        assertFalse(cleared.submitting)
        assertFalse(cleared.submitResultPending)
        assertNull(cleared.submitPendingMessage)
        assertNull(cleared.submitSuccessMessage)
        assertNull(cleared.error)
        assertTrue(cleared.loading)
        assertEquals(2, loadCalls)

        // 旧账号的提交响应（即使成功）不得出现在新账号，也不得解除新账号的加载态。
        submitGate.complete(BpmLeaveSubmitResult(BpmSubmitOutcome.SUCCESS, "旧账号提交成功"))
        runCurrent()
        val afterOld = viewModel.state.value
        assertNull(afterOld.submitSuccessMessage)
        assertFalse(afterOld.submitResultPending)
        assertNull(afterOld.form)
        assertTrue(afterOld.loading)
        coVerify(exactly = 1) { bpm.submitLeaveFormChecked(any(), any(), any(), any()) }

        newLoadGate.complete(Unit)
        runCurrent()
        assertEquals("new-account", viewModel.state.value.form?.docUnid)
        assertFalse(viewModel.state.value.loading)
        assertNull(viewModel.state.value.submitSuccessMessage)
    }

    @Test
    fun accountEpochChangeDuringSubmit_oldUnconfirmedResultCannotLockOrOverwriteNewAccount() = runTest(dispatcher) {
        val oldLoad = baseForm().copy(docUnid = "old-account-pending")
        val newLoad = baseForm().copy(docUnid = "new-account-clean")
        val newLoadGate = CompletableDeferred<Unit>()
        var loadCalls = 0
        coEvery { bpm.loadLeaveForm(any()) } coAnswers {
            loadCalls++
            if (loadCalls == 1) oldLoad else {
                newLoadGate.await()
                newLoad
            }
        }
        val submitGate = CompletableDeferred<BpmLeaveSubmitResult>()
        coEvery { bpm.submitLeaveFormChecked(any(), any(), any(), any()) } coAnswers { submitGate.await() }
        val viewModel = newVm()
        advanceUntilIdle()
        viewModel.updateField("reason", "旧账号待确认申请")
        viewModel.updateField("startTime", "2026-12-22 08:00")
        viewModel.updateField("endTime", "2026-12-23 08:00")
        viewModel.submit { }
        runCurrent()
        assertTrue(viewModel.state.value.submitting)

        accountEpoch.value = 1L
        casVersion.value = 2L
        runCurrent()
        assertNull(viewModel.state.value.form)
        assertTrue(viewModel.state.value.loading)
        assertFalse(viewModel.state.value.submitResultPending)

        submitGate.complete(BpmLeaveSubmitResult(BpmSubmitOutcome.RESULT_UNCONFIRMED, "旧账号提交结果待确认"))
        runCurrent()
        val afterOld = viewModel.state.value
        assertNull(afterOld.form)
        assertTrue(afterOld.loading)
        assertFalse(afterOld.submitting)
        assertFalse(afterOld.submitResultPending)
        assertNull(afterOld.submitPendingMessage)
        assertNull(afterOld.submitSuccessMessage)
        assertNull(afterOld.error)
        coVerify(exactly = 1) { bpm.submitLeaveFormChecked(any(), any(), any(), any()) }

        newLoadGate.complete(Unit)
        runCurrent()
        val afterNew = viewModel.state.value
        assertEquals("new-account-clean", afterNew.form?.docUnid)
        assertFalse(afterNew.loading)
        assertFalse(afterNew.submitResultPending)
        assertNull(afterNew.submitPendingMessage)
        assertTrue(afterNew.fieldValues.isEmpty())
        coVerify(exactly = 1) { bpm.submitLeaveFormChecked(any(), any(), any(), any()) }
    }

    @Test
    fun signOut_clearsFormApproverRemarkLoadingAndValidation_withoutReloading() = runTest(dispatcher) {
        stubLoads(baseForm())
        val viewModel = newVm()
        runCurrent()
        advanceUntilIdle()
        viewModel.updateRemark("退出前的备注")
        viewModel.selectApprover(teacherWang)
        viewModel.submit { } // 缺必填项，留下校验错误态
        assertTrue(viewModel.state.value.validationErrors.isNotEmpty())

        connectedKinds.value = emptySet()
        accountEpoch.value = 1L
        casVersion.value = 2L
        runCurrent()
        val state = viewModel.state.value
        assertFalse(state.casConnected)
        assertNull(state.form)
        assertEquals(0L, state.updatedAtMillis)
        assertTrue(state.fieldValues.isEmpty())
        assertNull(state.selectedApprover)
        assertEquals("", state.remark)
        assertTrue(state.validationErrors.isEmpty())
        assertFalse(state.loading)
        assertFalse(state.submitting)
        assertFalse(state.submitResultPending)
        assertNull(state.submitPendingMessage)
        assertNull(state.submitSuccessMessage)
        assertNull(state.error)
        assertEquals(1, loadCount)
    }

    @Test
    fun accountEpochChangeDuringFlowLoad_dropsLateStepsAndLateErrors() = runTest(dispatcher) {
        stubLoads(baseForm())
        val viewModel = newVm()
        runCurrent()
        advanceUntilIdle()
        val okItem = PortalAffairItem(id = "old-affair-ok", title = "旧账号申请A", tab = AffairTab.DONE)
        val failedItem = PortalAffairItem(id = "old-affair-fail", title = "旧账号申请B", tab = AffairTab.DONE)
        val okGate = CompletableDeferred<List<PortalFlowStep>>()
        val failedGate = CompletableDeferred<List<PortalFlowStep>>()
        coEvery { affairs.fetchFlowRecord(okItem) } coAnswers { okGate.await() }
        coEvery { affairs.fetchFlowRecord(failedItem) } coAnswers { failedGate.await() }

        viewModel.loadFlowRecord(okItem)
        viewModel.loadFlowRecord(failedItem)
        runCurrent()
        assertEquals(setOf(okItem.id, failedItem.id), viewModel.state.value.loadingFlowIds)

        accountEpoch.value = 1L
        casVersion.value = 2L
        runCurrent()
        val switched = viewModel.state.value
        assertTrue(switched.loadingFlowIds.isEmpty())
        assertTrue(switched.flowStepsByItemId.isEmpty())
        assertTrue(switched.emptyFlowIds.isEmpty())
        assertTrue(switched.flowErrorsByItemId.isEmpty())

        okGate.complete(listOf(PortalFlowStep(nodeName = "旧审批", operator = "旧账号", action = "通过")))
        failedGate.completeExceptionally(AppError.Server(500, "旧账号轨迹失败"))
        runCurrent()
        val afterOld = viewModel.state.value
        assertTrue(afterOld.loadingFlowIds.isEmpty())
        assertTrue(afterOld.flowStepsByItemId.isEmpty())
        assertTrue(afterOld.emptyFlowIds.isEmpty())
        assertTrue(afterOld.flowErrorsByItemId.isEmpty())
    }

    // ---------- 5. 写结果不确定：锁住再次提交，只能先核对或显式重填 ----------

    @Test
    fun unconfirmedSubmit_blocksDuplicateSubmit_keepsSuccessCardHidden_andRequiresExplicitReset() = runTest(dispatcher) {
        val old = baseForm().copy(docUnid = "doc-before-unconfirmed")
        val fresh = baseForm().copy(docUnid = "doc-after-manual-reset")
        stubLoads(old, fresh)
        val warning = "提交结果待确认，请先到「我的申请」核对，勿重复提交。"
        coEvery { bpm.submitLeaveFormChecked(any(), any(), any(), any()) } returns
            BpmLeaveSubmitResult(BpmSubmitOutcome.RESULT_UNCONFIRMED, warning)
        val viewModel = newVm()
        runCurrent()
        advanceUntilIdle()
        viewModel.updateField("reason", "发烧就医")
        viewModel.updateField("startTime", "2026-12-22 08:00")
        viewModel.updateField("endTime", "2026-12-23 08:00")
        viewModel.submit { }
        runCurrent()

        val pending = viewModel.state.value
        assertTrue(pending.submitResultPending)
        assertEquals(warning, pending.submitPendingMessage)
        assertFalse(pending.submitting)
        assertNull(pending.submitSuccessMessage)
        assertNull(pending.error)
        // 草稿保留用于返回修改，但 UI 的待确认卡片优先返回，不展示可编辑表单/提交按钮。
        assertEquals("doc-before-unconfirmed", pending.form?.docUnid)

        // 同一草稿再次点击提交、甚至重复调用 submit，均不得重新 POST。
        viewModel.submit { }
        viewModel.submit { }
        runCurrent()
        coVerify(exactly = 1) { bpm.submitLeaveFormChecked(any(), any(), any(), any()) }
        assertTrue(viewModel.state.value.submitResultPending)
        assertEquals("doc-before-unconfirmed", viewModel.state.value.form?.docUnid)

        // 普通成功复位入口不能把未知结果当作已提交后清空/重载。
        viewModel.resetAfterSuccess()
        assertTrue(viewModel.state.value.submitResultPending)
        assertEquals("doc-before-unconfirmed", viewModel.state.value.form?.docUnid)
        assertEquals(1, loadCount)

        // 用户显式选择已核对后重填：才清空旧草稿与标记并重新加载。
        viewModel.resetAfterUnconfirmed()
        val reset = viewModel.state.value
        assertNull(reset.form)
        assertFalse(reset.submitResultPending)
        assertNull(reset.submitPendingMessage)
        assertTrue(reset.fieldValues.isEmpty())
        assertTrue(reset.loading)
        assertFalse(reset.submitting)
        runCurrent()
        assertEquals("doc-after-manual-reset", viewModel.state.value.form?.docUnid)
        assertFalse(viewModel.state.value.submitResultPending)
        assertNull(viewModel.state.value.submitPendingMessage)
        coVerify(exactly = 1) { bpm.submitLeaveFormChecked(any(), any(), any(), any()) }
    }

    @Test
    fun explicitBusinessRejection_isRetryable_andNeverEntersUnconfirmedState() = runTest(dispatcher) {
        stubLoads(baseForm())
        var submitCalls = 0
        coEvery { bpm.submitLeaveFormChecked(any(), any(), any(), any()) } coAnswers {
            submitCalls++
            if (submitCalls == 1) {
                BpmLeaveSubmitResult(BpmSubmitOutcome.REJECTED, "请假事由不合规，请修改后重试")
            } else {
                BpmLeaveSubmitResult(BpmSubmitOutcome.SUCCESS, "已提交")
            }
        }
        val viewModel = newVm()
        runCurrent()
        advanceUntilIdle()
        viewModel.updateField("reason", "发烧就医")
        viewModel.updateField("startTime", "2026-12-22 08:00")
        viewModel.updateField("endTime", "2026-12-23 08:00")
        viewModel.submit { }
        runCurrent()
        val rejected = viewModel.state.value
        assertFalse(rejected.submitting)
        assertFalse(rejected.submitResultPending)
        assertNull(rejected.submitPendingMessage)
        assertNull(rejected.submitSuccessMessage)
        assertEquals("请假事由不合规，请修改后重试", rejected.error)
        assertEquals("发烧就医", rejected.fieldValues["reason"])
        assertEquals(teacherLi, rejected.selectedApprover)

        // 明确业务拒绝不锁定表单；用户修正后可正常再次提交。
        viewModel.updateField("reason", "发烧就医，已告知辅导员")
        assertNull(viewModel.state.value.error)
        viewModel.submit { }
        runCurrent()
        val accepted = viewModel.state.value
        assertFalse(accepted.submitResultPending)
        assertEquals("已提交", accepted.submitSuccessMessage)
        assertNull(accepted.error)
        coVerify(exactly = 2) { bpm.submitLeaveFormChecked(any(), any(), any(), any()) }
    }

    // ---------- 6. 未保存草稿判定：状态初始化/编辑/审批人/第二 Tab/提交成功 ----------

    @Test
    fun draftPolicy_matchesLoadedState_forClearingPrefillApproverAndSuccessSuppression() = runTest(dispatcher) {
        val prefilled = baseForm().copy(
            fields = baseForm().fields.map { f ->
                if (f.key == "reason") f.copy(value = "预填事由") else f
            },
            initialValues = mapOf("reason" to "预填事由"),
        )
        stubLoads(prefilled)
        coEvery { bpm.submitLeaveFormChecked(any(), any(), any(), any()) } returns
            BpmLeaveSubmitResult(BpmSubmitOutcome.SUCCESS, "已提交")
        val viewModel = newVm()
        runCurrent()
        advanceUntilIdle()

        fun draftOn(tab: Int): Boolean {
            val s = viewModel.state.value
            return LeaveDraftPolicy.shouldInterceptBack(
                mainTab = tab,
                form = s.form,
                fieldValues = s.fieldValues,
                selectedApprover = s.selectedApprover,
                remark = s.remark,
                submitSuccessMessage = s.submitSuccessMessage,
            )
        }

        // 加载完成、未编辑：基线预填值与默认审批人（firstOrNull）不构成草稿。
        assertEquals("预填事由", viewModel.state.value.fieldValues["reason"])
        assertEquals(teacherLi, viewModel.state.value.selectedApprover)
        assertFalse(draftOn(0))
        assertFalse(draftOn(1))

        // 清空预填字段：即使 current 为空也必须判定为草稿，且第二 Tab 同样拦截。
        viewModel.updateField("reason", "")
        assertTrue(draftOn(0))
        assertTrue(draftOn(1))

        // 恢复预填后草稿消失；仅切换审批人也必须识别为草稿。
        viewModel.updateField("reason", "预填事由")
        assertFalse(draftOn(0))
        viewModel.selectApprover(teacherWang)
        assertTrue(draftOn(0))
        assertTrue(draftOn(1))

        // 补齐合法值并提交成功：成功态下两个 Tab 都抑制提示。
        viewModel.updateField("startTime", "2026-12-22 08:00")
        viewModel.updateField("endTime", "2026-12-23 08:00")
        viewModel.submit { }
        runCurrent()
        assertEquals("已提交", viewModel.state.value.submitSuccessMessage)
        assertFalse(draftOn(0))
        assertFalse(draftOn(1))
        coVerify(exactly = 1) { bpm.submitLeaveFormChecked(any(), any(), any(), any()) }
    }
}
