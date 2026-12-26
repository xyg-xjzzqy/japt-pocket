package com.japt.pocket.v2.feature.leave

import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import com.japt.pocket.v2.core.designsystem.AppRadii
import com.japt.pocket.v2.core.designsystem.opaqueCardColor
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.CorporateButtonShape
import com.japt.pocket.v2.core.designsystem.HyperPullToRefreshBox
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.ExpressiveSectionHeader
import com.japt.pocket.v2.core.designsystem.FreshnessBadge
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import com.japt.pocket.v2.core.designsystem.SkeletonHeroCard
import com.japt.pocket.v2.core.designsystem.SkeletonListItems
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.hyperSpringPress
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.bpm.BpmApproverOption
import com.japt.pocket.v2.data.bpm.BpmField
import com.japt.pocket.v2.data.bpm.BpmFieldKind
import com.japt.pocket.v2.data.bpm.BpmFormParser
import com.japt.pocket.v2.data.bpm.BpmLeaveForm
import com.japt.pocket.v2.data.bpm.BpmSubmitOutcome
import com.japt.pocket.v2.data.bpm.LeaveRepository
import com.japt.pocket.v2.data.portal.AffairTab
import com.japt.pocket.v2.data.portal.PortalAffairItem
import com.japt.pocket.v2.data.portal.PortalAffairRepository
import com.japt.pocket.v2.data.portal.PortalFlowStep
import com.japt.pocket.v2.domain.auth.AuthKind
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.inject.Inject

data class LeaveUiState(
    val casConnected: Boolean = false,
    val form: BpmLeaveForm? = null,
    val updatedAtMillis: Long = 0L,
    val fieldValues: Map<String, String> = emptyMap(),
    val selectedApprover: BpmApproverOption? = null,
    val remark: String = "",
    val validationErrors: Set<String> = emptySet(),
    val loading: Boolean = false,
    val submitting: Boolean = false,
    val requiresLogin: Boolean = false,
    val error: String? = null,
    val submitSuccessMessage: String? = null,
    /** 未知写结果：服务端可能已建单，禁止再次提交，只能先到“我的申请”核对。 */
    val submitResultPending: Boolean = false,
    val submitPendingMessage: String? = null,
    val affairTab: AffairTab = AffairTab.APPLY,
    val affairs: List<PortalAffairItem> = emptyList(),
    val affairsUpdatedAt: Long = 0L,
    val affairsLoading: Boolean = false,
    val affairsError: String? = null,
    val flowStepsByItemId: Map<String, List<PortalFlowStep>> = emptyMap(),
    val loadingFlowIds: Set<String> = emptySet(),
    val emptyFlowIds: Set<String> = emptySet(),
    val flowErrorsByItemId: Map<String, String> = emptyMap(),
)

@HiltViewModel
class LeaveViewModel @Inject constructor(
    private val authSession: AuthSessionController,
    private val leaveRepository: LeaveRepository,
    private val affairRepo: PortalAffairRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(
        LeaveUiState(casConnected = authSession.isConnected(AuthKind.CAS)),
    )
    val state: StateFlow<LeaveUiState> = _state.asStateFlow()

    private val selectedAffairTab = MutableStateFlow(AffairTab.APPLY)
    private var activeProcessId: String = SchoolConfig.BPM_LEAVE_PROCESS_ID
    private var loadJob: Job? = null
    private var affairJob: Job? = null
    private var submitJob: Job? = null
    private val flowJobs = mutableMapOf<String, Job>()
    private var lastCasVersion = Long.MIN_VALUE
    private var lastAccountEpoch: Long = authSession.currentCasAccountEpoch()
    private var initialDelayDone = false
    // 提交成功后到下一次加载成功之间，旧缓存（可能仍是刚提交的那份表单）不得重新进入可提交状态。
    private var discardCachedFormUntilFreshLoad = false

    init {
        viewModelScope.launch {
            leaveRepository.observeCachedLeaveForm().collect { cached ->
                val epoch = authSession.currentCasAccountEpoch()
                if (epoch != lastAccountEpoch || epoch != authSession.currentCasAccountEpoch()) return@collect
                if (activeProcessId != SchoolConfig.BPM_LEAVE_PROCESS_ID) return@collect
                if (discardCachedFormUntilFreshLoad) return@collect
                val form = cached?.value ?: return@collect
                _state.update { cur ->
                    if (epoch != authSession.currentCasAccountEpoch()) {
                        cur
                    } else if (cur.form != null && cur.updatedAtMillis >= cached.updatedAtMillis) {
                        cur
                    } else {
                        cur.applyForm(form, cached.updatedAtMillis, preserveUserEdits = false)
                    }
                }
            }
        }
        viewModelScope.launch {
            @OptIn(ExperimentalCoroutinesApi::class)
            selectedAffairTab.flatMapLatest { tab ->
                affairRepo.observe(tab).map { tab to it }
            }.collect { (tab, cached) ->
                val epoch = authSession.currentCasAccountEpoch()
                if (epoch != lastAccountEpoch || epoch != authSession.currentCasAccountEpoch()) return@collect
                _state.update { cur ->
                    if (epoch != authSession.currentCasAccountEpoch() || cur.affairTab != tab) {
                        cur
                    } else {
                        cur.copy(
                            affairs = cached?.value?.items.orEmpty(),
                            affairsUpdatedAt = cached?.updatedAtMillis ?: 0L,
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            combine(
                authSession.connectedKinds,
                authSession.casSessionVersion,
                authSession.casAccountEpoch,
            ) { kinds, ver, epoch -> Triple(AuthKind.CAS in kinds, ver, epoch) }
                .distinctUntilChanged()
                .collect { (connected, ver, epoch) ->
                    val epochChanged = epoch != lastAccountEpoch
                    if (epochChanged) {
                        // 账号代次是身份边界：先作废旧账号所有在途工作并清空整个页面，再考虑为新账号加载。
                        lastAccountEpoch = epoch
                        resetForAccountBoundary(connected)
                    }
                    val changed = epochChanged || (lastCasVersion != Long.MIN_VALUE && ver != lastCasVersion)
                    lastCasVersion = ver
                    _state.update {
                        it.copy(
                            casConnected = connected,
                            requiresLogin = if (connected) false else it.requiresLogin,
                        )
                    }
                    if (connected && (changed || _state.value.form == null)) {
                        if (!initialDelayDone) {
                            initialDelayDone = true
                            delay(220L)
                        }
                        loadForm()
                    }
                    if (connected && changed) {
                        refreshAffairs()
                    }
                }
        }
    }

    /**
     * 退出/换号时一次性清空表单、审批人、备注、校验、提示、申请列表与流程轨迹，并取消所有旧账号 IO。
     * loading/submitting 不能沿用旧请求的状态；重置为可交互的空页，连接态由新会话事件/调用方决定。
     */
    private fun resetForAccountBoundary(connected: Boolean) {
        loadJob?.cancel()
        loadJob = null
        affairJob?.cancel()
        affairJob = null
        submitJob?.cancel()
        submitJob = null
        flowJobs.values.forEach { it.cancel() }
        flowJobs.clear()
        activeProcessId = SchoolConfig.BPM_LEAVE_PROCESS_ID
        selectedAffairTab.value = AffairTab.APPLY
        discardCachedFormUntilFreshLoad = true
        _state.value = LeaveUiState(casConnected = connected)
    }

    private fun isAccountCurrent(epoch: Long): Boolean =
        epoch == lastAccountEpoch && epoch == authSession.currentCasAccountEpoch()

    fun selectAffairTab(tab: AffairTab) {
        if (selectedAffairTab.value == tab) {
            if (_state.value.affairs.isEmpty() && !_state.value.affairsLoading) {
                refreshAffairs(tab)
            }
            return
        }
        selectedAffairTab.value = tab
        _state.update {
            it.copy(
                affairTab = tab,
                affairs = emptyList(),
                affairsUpdatedAt = 0L,
                affairsError = null,
            )
        }
        if (authSession.isConnected(AuthKind.CAS)) {
            refreshAffairs(tab)
        }
    }

    /** 返回本次真实刷新 Job；未登录或不是当前选中的事务页时不产生可绑定任务。 */
    fun refreshAffairs(tab: AffairTab = selectedAffairTab.value): Job? {
        if (!authSession.isConnected(AuthKind.CAS) || tab != selectedAffairTab.value) return null
        affairJob?.cancel()
        val epoch = authSession.currentCasAccountEpoch()
        val job = viewModelScope.launch {
            if (!isAccountCurrent(epoch)) return@launch
            _state.update {
                if (!isAccountCurrent(epoch)) {
                    it
                } else {
                    it.copy(
                        affairTab = tab,
                        affairsLoading = true,
                        affairsError = null,
                        requiresLogin = false,
                    )
                }
            }
            try {
                val items = affairRepo.refresh(tab)
                if (!isAccountCurrent(epoch)) throw CancellationException("账号已切换，忽略旧事务响应")
                val now = System.currentTimeMillis()
                _state.update { cur ->
                    if (!isAccountCurrent(epoch) || cur.affairTab != tab) {
                        cur
                    } else {
                        cur.copy(
                            affairs = items,
                            affairsUpdatedAt = now,
                            affairsLoading = false,
                            affairsError = null,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                if (!isAccountCurrent(epoch)) return@launch
                _state.update {
                    it.copy(
                        affairsLoading = false,
                        requiresLogin = true,
                        affairsError = e.toUserMessage(),
                    )
                }
            } catch (e: Throwable) {
                if (!isAccountCurrent(epoch)) return@launch
                _state.update {
                    it.copy(
                        affairsLoading = false,
                        affairsError = e.toUserMessage(),
                    )
                }
            }
        }
        affairJob = job
        return job
    }

    fun loadFlowRecord(item: PortalAffairItem) {
        val cur = _state.value
        if (item.id in cur.flowStepsByItemId || item.id in cur.loadingFlowIds || item.id in cur.emptyFlowIds) return
        val epoch = authSession.currentCasAccountEpoch()
        val job = viewModelScope.launch {
            if (!isAccountCurrent(epoch)) return@launch
            _state.update {
                if (!isAccountCurrent(epoch)) {
                    it
                } else {
                    it.copy(
                        loadingFlowIds = it.loadingFlowIds + item.id,
                        flowErrorsByItemId = it.flowErrorsByItemId - item.id,
                    )
                }
            }
            try {
                val steps = affairRepo.fetchFlowRecord(item)
                if (!isAccountCurrent(epoch)) throw CancellationException("账号已切换，忽略旧审批轨迹响应")
                _state.update { s ->
                    if (!isAccountCurrent(epoch)) {
                        s
                    } else {
                        s.copy(
                            loadingFlowIds = s.loadingFlowIds - item.id,
                            flowStepsByItemId = if (steps.isNotEmpty()) s.flowStepsByItemId + (item.id to steps) else s.flowStepsByItemId,
                            emptyFlowIds = if (steps.isEmpty()) s.emptyFlowIds + item.id else s.emptyFlowIds,
                            flowErrorsByItemId = s.flowErrorsByItemId - item.id,
                        )
                    }
                }
            } catch (e: CancellationException) {
                if (isAccountCurrent(epoch)) {
                    _state.update { it.copy(loadingFlowIds = it.loadingFlowIds - item.id) }
                }
                throw e
            } catch (e: Throwable) {
                if (!isAccountCurrent(epoch)) return@launch
                // 失败不写 emptyFlowIds：空轨迹只有服务端明确返回空列表时才可缓存，失败必须可重试。
                _state.update {
                    it.copy(
                        loadingFlowIds = it.loadingFlowIds - item.id,
                        flowErrorsByItemId = it.flowErrorsByItemId + (item.id to e.toUserMessage()),
                    )
                }
            }
        }
        flowJobs[item.id] = job
    }

    fun bindProcess(processId: String) {
        val target = processId.ifBlank { SchoolConfig.BPM_LEAVE_PROCESS_ID }
        if (target == activeProcessId) return
        activeProcessId = target
        loadJob?.cancel()
        loadJob = null
        _state.update {
            it.copy(
                form = null,
                updatedAtMillis = 0L,
                fieldValues = emptyMap(),
                selectedApprover = null,
                validationErrors = emptySet(),
                error = null,
                submitSuccessMessage = null,
                submitResultPending = false,
                submitPendingMessage = null,
            )
        }
        if (authSession.isConnected(AuthKind.CAS)) {
            loadForm()
        }
    }

    /**
     * @param preserveEdits 用户下拉刷新且已有未保存编辑时为 true：只更新表单结构，保留当前填写内容/审批人/备注。
     * @return 本次真实加载 Job；未登录或有加载在途时返回 null。
     */
    fun loadForm(preserveEdits: Boolean = false): Job? {
        if (!authSession.isConnected(AuthKind.CAS) || loadJob?.isActive == true) return null
        val targetProcessId = activeProcessId
        val epoch = authSession.currentCasAccountEpoch()
        val job = viewModelScope.launch {
            if (!isAccountCurrent(epoch)) return@launch
            _state.update {
                if (!isAccountCurrent(epoch)) {
                    it
                } else {
                    it.copy(
                        loading = true,
                        error = null,
                        requiresLogin = false,
                        submitSuccessMessage = null,
                    )
                }
            }
            try {
                val form = leaveRepository.loadLeaveForm(processId = targetProcessId)
                if (!isAccountCurrent(epoch) || activeProcessId != targetProcessId) {
                    throw CancellationException("账号或流程已切换，忽略旧表单响应")
                }
                val now = System.currentTimeMillis()
                _state.update { cur ->
                    if (!isAccountCurrent(epoch) || activeProcessId != targetProcessId) {
                        cur
                    } else {
                        discardCachedFormUntilFreshLoad = false
                        cur.applyForm(form, now, preserveUserEdits = preserveEdits && cur.form != null)
                            .copy(loading = false, error = null, requiresLogin = false)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                if (!isAccountCurrent(epoch) || activeProcessId != targetProcessId) return@launch
                _state.update { it.copy(loading = false, requiresLogin = true, error = e.toUserMessage()) }
            } catch (e: Throwable) {
                if (!isAccountCurrent(epoch) || activeProcessId != targetProcessId) return@launch
                _state.update { it.copy(loading = false, error = e.toUserMessage()) }
            }
        }
        loadJob = job
        return job
    }

    fun updateField(key: String, value: String) {
        _state.update { cur ->
            val nextMap = (cur.fieldValues + (key to value)).toMutableMap()
            val form = cur.form
            // 起止日期/时间变动时自动推算并回填请假天数，告别手动心算
            if (form != null) {
                val changedField = form.fields.firstOrNull { it.key == key }
                if (changedField != null && changedField.kind in setOf(BpmFieldKind.DATE, BpmFieldKind.DATETIME)) {
                    val startField = form.fields.firstOrNull {
                        it.kind in setOf(BpmFieldKind.DATE, BpmFieldKind.DATETIME) &&
                            (it.label.contains("开始") || it.label.contains("离校") || it.key.lowercase().contains("ks") || it.key.lowercase().contains("start"))
                    }
                    val endField = form.fields.firstOrNull {
                        it.kind in setOf(BpmFieldKind.DATE, BpmFieldKind.DATETIME) &&
                            it.key != startField?.key &&
                            (it.label.contains("结束") || it.label.contains("返校") || it.key.lowercase().contains("js") || it.key.lowercase().contains("end"))
                    }
                    val daysField = form.fields.firstOrNull {
                        it.kind == BpmFieldKind.NUMBER &&
                            (it.label.contains("天") || it.key.lowercase().contains("day") || it.key.lowercase().contains("ts"))
                    }
                    var autoFilledKey: String? = null
                    if (startField != null && endField != null && daysField != null) {
                        val sVal = nextMap[startField.key].orEmpty()
                        val eVal = nextMap[endField.key].orEmpty()
                        val computed = computeLeaveDays(sVal, eVal)
                        if (computed != null) {
                            nextMap[daysField.key] = computed
                            autoFilledKey = daysField.key
                        } else if (sVal.isNotBlank() && eVal.isNotBlank()) {
                            // 结束早于开始或起止相同：之前自动回填的天数已经失效，必须清掉。
                            nextMap[daysField.key] = ""
                            autoFilledKey = daysField.key
                        }
                    }
                    return@update cur.copy(
                        fieldValues = nextMap,
                        validationErrors = cur.validationErrors - key - listOfNotNull(autoFilledKey).toSet(),
                        error = null,
                    )
                }
            }
            cur.copy(
                fieldValues = nextMap,
                validationErrors = cur.validationErrors - key,
                error = null,
            )
        }
    }

    fun selectApprover(approver: BpmApproverOption) {
        _state.update { it.copy(selectedApprover = approver) }
    }

    fun updateRemark(text: String) {
        _state.update { it.copy(remark = text) }
    }

    fun resetAfterSuccess() {
        if (_state.value.submitting || _state.value.submitResultPending) return
        clearAndReloadForm()
    }

    /** 仅由用户核对完“我的申请”后显式调用：明确承担再次填写/提交的责任，绝不由失败回调自动触发。 */
    fun resetAfterUnconfirmed() {
        val cur = _state.value
        if (!cur.submitResultPending || cur.submitting) return
        clearAndReloadForm()
    }

    private fun clearAndReloadForm() {
        // 作废在途加载（可能带回旧表单或旧缓存），并立即清空一切可提交状态。
        loadJob?.cancel()
        loadJob = null
        discardCachedFormUntilFreshLoad = true
        _state.update {
            it.copy(
                form = null,
                updatedAtMillis = 0L,
                fieldValues = emptyMap(),
                selectedApprover = null,
                remark = "",
                validationErrors = emptySet(),
                submitting = false,
                error = null,
                submitSuccessMessage = null,
                submitResultPending = false,
                submitPendingMessage = null,
                requiresLogin = false,
                loading = true,
            )
        }
        if (loadForm() == null) {
            // 未登录：不保持 loading 假态，交由登录失效/未连接页面处理。
            _state.update {
                it.copy(
                    loading = false,
                    requiresLogin = !authSession.isConnected(AuthKind.CAS),
                )
            }
        }
    }

    fun submit(onValidationFailed: (List<String>) -> Unit) {
        val epoch = authSession.currentCasAccountEpoch()
        val cur = _state.value
        val form = cur.form ?: return
        if (cur.submitting || cur.submitResultPending || !isAccountCurrent(epoch)) return

        val audit = BpmFormParser.auditSubmission(form, cur.fieldValues)
        if (audit.blockers.isNotEmpty()) {
            _state.update {
                it.copy(
                    validationErrors = emptySet(),
                    error = audit.blockers.first(),
                    submitSuccessMessage = null,
                )
            }
            return
        }
        val rangeIssue = leaveDateRangeIssue(form, cur.fieldValues)
        if (rangeIssue != null) {
            _state.update {
                it.copy(
                    validationErrors = emptySet(),
                    error = rangeIssue,
                    submitSuccessMessage = null,
                )
            }
            return
        }
        if (audit.missingRequired.isNotEmpty()) {
            _state.update { it.copy(validationErrors = audit.missingRequired.map { f -> f.key }.toSet()) }
            onValidationFailed(audit.missingLabels)
            return
        }

        val job = viewModelScope.launch {
            if (!isAccountCurrent(epoch)) return@launch
            _state.update {
                if (!isAccountCurrent(epoch)) {
                    it
                } else {
                    it.copy(
                        submitting = true,
                        error = null,
                        requiresLogin = false,
                        submitResultPending = false,
                        submitPendingMessage = null,
                    )
                }
            }
            try {
                val result = leaveRepository.submitLeaveFormChecked(
                    form = form,
                    values = cur.fieldValues,
                    selectedApprover = cur.selectedApprover,
                    remark = cur.remark,
                )
                if (!isAccountCurrent(epoch)) throw CancellationException("账号已切换，忽略旧提交结果")
                when (result.outcome) {
                    BpmSubmitOutcome.SUCCESS -> {
                        _state.update {
                            if (!isAccountCurrent(epoch)) {
                                it
                            } else {
                                it.copy(
                                    submitting = false,
                                    submitSuccessMessage = result.message,
                                    submitResultPending = false,
                                    submitPendingMessage = null,
                                    error = null,
                                )
                            }
                        }
                        // 后台同步最新「我的申请」列表，便于用户一键查看刚提交的请假进度
                        viewModelScope.launch {
                            if (isAccountCurrent(epoch)) {
                                runCatching { affairRepo.refresh(AffairTab.APPLY) }
                            }
                        }
                    }
                    BpmSubmitOutcome.RESULT_UNCONFIRMED -> {
                        _state.update {
                            if (!isAccountCurrent(epoch)) {
                                it
                            } else {
                                it.copy(
                                    submitting = false,
                                    submitSuccessMessage = null,
                                    submitResultPending = true,
                                    submitPendingMessage = result.message,
                                    error = null,
                                )
                            }
                        }
                    }
                    BpmSubmitOutcome.REJECTED -> {
                        _state.update {
                            if (!isAccountCurrent(epoch)) {
                                it
                            } else {
                                it.copy(
                                    submitting = false,
                                    submitResultPending = false,
                                    submitPendingMessage = null,
                                    error = result.message,
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                if (!isAccountCurrent(epoch)) return@launch
                _state.update { it.copy(submitting = false, requiresLogin = true, error = e.toUserMessage()) }
            } catch (e: Throwable) {
                if (!isAccountCurrent(epoch)) return@launch
                _state.update { it.copy(submitting = false, error = e.toUserMessage()) }
            }
        }
        submitJob = job
    }

    private fun LeaveUiState.applyForm(
        form: BpmLeaveForm,
        updatedAt: Long,
        preserveUserEdits: Boolean,
    ): LeaveUiState {
        val mergedValues = buildMap {
            putAll(form.initialValues)
            form.fields.forEach { f ->
                if (!f.key.startsWith("__") && f.value.isNotEmpty()) {
                    put(f.key, f.value)
                }
            }
            if (preserveUserEdits) putAll(fieldValues)
        }
        val approver = selectedApprover?.takeIf { prev ->
            form.approvers.any { it.nodeId == prev.nodeId && it.userId == prev.userId }
        } ?: form.approvers.firstOrNull()
        return copy(
            form = form,
            updatedAtMillis = updatedAt,
            fieldValues = mergedValues,
            selectedApprover = approver,
            validationErrors = emptySet(),
        )
    }
}

private data class FormGroup(
    val sectionTitle: String?,
    val fields: List<BpmField>,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LeaveScreen(
    initialTab: Int = 0,
    processId: String = SchoolConfig.BPM_LEAVE_PROCESS_ID,
    pageTitle: String = "",
    onBack: () -> Unit,
    onOpenLogin: (AuthKind) -> Unit,
    viewModel: LeaveViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val isStandardLeave = processId == SchoolConfig.BPM_LEAVE_PROCESS_ID
    var mainTab by rememberSaveable(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 1)) }
    val reduceMotion = rememberReduceMotion()

    LaunchedEffect(processId) {
        viewModel.bindProcess(processId)
    }

    var pickerSelectField by remember { mutableStateOf<BpmField?>(null) }
    var dateField by remember { mutableStateOf<BpmField?>(null) }
    var pendingDateTimeDate by remember { mutableStateOf<Pair<BpmField, LocalDate>?>(null) }
    var timeOnlyField by remember { mutableStateOf<BpmField?>(null) }
    var showDiscardDialog by remember { mutableStateOf(false) }

    val form = state.form
    val hasUnsavedDraft = remember(form, state.fieldValues, state.selectedApprover, state.remark, state.submitSuccessMessage) {
        LeaveDraftPolicy.shouldInterceptBack(
            mainTab = mainTab,
            form = form,
            fieldValues = state.fieldValues,
            selectedApprover = state.selectedApprover,
            remark = state.remark,
            submitSuccessMessage = state.submitSuccessMessage,
        )
    }

    fun attemptBack() {
        if (hasUnsavedDraft) {
            showDiscardDialog = true
        } else {
            onBack()
        }
    }

    BackHandler(enabled = hasUnsavedDraft) {
        showDiscardDialog = true
    }
    val readonlySummaryFields = remember(form, state.fieldValues) {
        form?.fields
            ?.filter { it.kind == BpmFieldKind.READONLY }
            ?.filter { (state.fieldValues[it.key] ?: it.value).isNotBlank() }
            .orEmpty()
    }
    val editableGroups = remember(form) {
        buildEditableGroups(form?.fields.orEmpty())
    }
    val submissionAudit = remember(form, state.fieldValues) {
        form?.let { BpmFormParser.auditSubmission(it, state.fieldValues) }
    }
    val dateRangeIssue = remember(form, state.fieldValues) {
        form?.let { leaveDateRangeIssue(it, state.fieldValues) }
    }

    LaunchedEffect(state.submitSuccessMessage) {
        if (!state.submitSuccessMessage.isNullOrBlank()) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    LaunchedEffect(mainTab, state.casConnected) {
        if (mainTab == 1 && state.casConnected && state.affairs.isEmpty() && !state.affairsLoading) {
            viewModel.refreshAffairs()
        }
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text("放弃当前填写的内容？") },
            text = { Text("返回后尚未提交的内容不会保存。") },
            confirmButton = {
                Button(
                    onClick = {
                        showDiscardDialog = false
                        onBack()
                    },
                ) {
                    Text("放弃并返回")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }) {
                    Text("继续填写")
                }
            },
        )
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        snackbarHost = { AppleCenterHudHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (mainTab == 0) {
                            pageTitle.ifBlank { form?.title?.ifBlank { "请假与事务" } ?: "请假与事务" }
                        } else {
                            "我的申请与进度"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    AppleGlassBackButton(::attemptBack)
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            PrimaryTabRow(selectedTabIndex = mainTab) {
                listOf(if (isStandardLeave) "发起请假" else "填写表单", "我的申请").forEachIndexed { idx, label ->
                    Tab(
                        selected = mainTab == idx,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            mainTab = idx
                        },
                        text = { Text(label) },
                    )
                }
            }

            AnimatedContent(
                targetState = mainTab,
                transitionSpec = {
                    fadeIn(
                        animationSpec = if (reduceMotion) snap<Float>() else AppMotion.enterSpec<Float>(),
                    ) togetherWith fadeOut(
                        animationSpec = if (reduceMotion) snap<Float>() else AppMotion.exitSpec<Float>(),
                    )
                },
                label = "leave_main_tab",
                modifier = Modifier.weight(1f),
            ) { activeTab ->
                if (activeTab == 1) {
                    AffairsTrackerTab(
                        state = state,
                        onOpenLogin = onOpenLogin,
                        onSelectTab = { tab ->
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.selectAffairTab(tab)
                        },
                        onRefresh = { viewModel.refreshAffairs() },
                        onLoadFlow = viewModel::loadFlowRecord,
                        onSwitchToApply = { mainTab = 0 },
                    )
                } else {
        HyperPullToRefreshBox(
            onRefreshJob = { viewModel.loadForm(preserveEdits = hasUnsavedDraft) },
            enabled = state.casConnected,
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (!state.casConnected) {
                    item(key = "not_connected") {
                        EmptyStateCard(
                            icon = AppIcons.EventNote,
                            title = "先登录校园账号",
                            message = "登录后即可填写表单并查看审批进度。",
                            actionLabel = "登录校园账号",
                            onAction = { onOpenLogin(AuthKind.CAS) },
                        )
                    }
                    return@LazyColumn
                }

                if (!state.submitSuccessMessage.isNullOrBlank()) {
                    item(key = "submit_success") {
                        BentoCard(
                            modifier = Modifier.fillMaxWidth(),
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                MorphIcon(AppIcons.CheckCircle, contentDescription = null, active = true, drawOnEnter = true)
                                Text(
                                    if (isStandardLeave) "请假申请已提交" else "申请已提交",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                state.submitSuccessMessage.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(Modifier.height(14.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = {
                                        viewModel.selectAffairTab(AffairTab.APPLY)
                                        mainTab = 1
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("查看进度")
                                }
                                HyperSecondaryButton(
                                    onClick = viewModel::resetAfterSuccess,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("再填一份")
                                }
                            }
                        }
                    }
                    return@LazyColumn
                }

                if (state.submitResultPending) {
                    item(key = "submit_unconfirmed") {
                        BentoCard(
                            modifier = Modifier.fillMaxWidth(),
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                MorphIcon(AppIcons.Warning, contentDescription = null, active = true)
                                Text(
                                    "提交结果待确认",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                state.submitPendingMessage
                                    ?: "服务端可能已经受理申请，请先到「我的申请」核对是否已生成记录，勿重复提交。",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(Modifier.height(14.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = {
                                        // 仅切到列表核对，不把旧表单或待确认标记带入新事务，也不自动重新填写/提交。
                                        viewModel.selectAffairTab(AffairTab.APPLY)
                                        mainTab = 1
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("核对我的申请", maxLines = 1, softWrap = false)
                                }
                                HyperSecondaryButton(
                                    onClick = viewModel::resetAfterUnconfirmed,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("重新填写", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                    return@LazyColumn
                }

                if (state.loading && form == null) {
                    item(key = "loading_hero") { SkeletonHeroCard() }
                    item(key = "loading_list") { SkeletonListItems(count = 4) }
                    return@LazyColumn
                }

                if (state.requiresLogin) {
                    item(key = "relogin") {
                        ErrorStateCard(
                            title = "登录状态已失效",
                            message = state.error ?: "事务中心会话已过期，请重新连接校园账号。",
                            primaryLabel = "重新连接",
                            onPrimary = { onOpenLogin(AuthKind.CAS) },
                        )
                    }
                } else if (!state.error.isNullOrBlank()) {
                    item(key = "error") {
                        ErrorStateCard(
                            title = if (form == null) "表单加载未成功" else "提交未成功",
                            message = state.error.orEmpty(),
                            primaryLabel = "重试拉取",
                            onPrimary = viewModel::loadForm,
                        )
                    }
                }

                if (form == null) return@LazyColumn

                // 1. 顶部流程状态卡（Miuix 大圆角纯白卡片）
                item(key = "form_header") {
                    PrecisionSurface(
                        shape = MaterialTheme.shapes.extraLarge,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(AppSpacing.CardPadding)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(AppRadii.Control),
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        MorphIcon(AppIcons.EventNote, contentDescription = null, size = 18.dp, active = true)
                                    }
                                }
                                Text(
                                    text = form.title.ifBlank { "学生请假申请" },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                if (form.currentNodeName.isNotBlank()) {
                                    StatusPill(
                                        text = form.currentNodeName,
                                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                                        contentColor = MaterialTheme.colorScheme.primary,
                                        showDot = true,
                                        dotColor = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = if (isStandardLeave) "填写下方信息提交审批" else "请核对信息并填写",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                FreshnessBadge(updatedAtMillis = state.updatedAtMillis)
                            }
                        }
                    }
                }

                // 2. 自动预填的申请人信息（2 列摘要）
                if (readonlySummaryFields.isNotEmpty()) {
                    item(key = "readonly_summary") {
                        BentoCard(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                MorphIcon(
                                    AppIcons.PersonOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    size = 18.dp,
                                )
                                Text(
                                    "自动预填信息",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                            val pairs = readonlySummaryFields.chunked(2)
                            pairs.forEachIndexed { rowIdx, pair ->
                                if (rowIdx > 0) Spacer(Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    pair.forEach { field ->
                                        val displayVal = resolveDisplayValue(field, state.fieldValues[field.key] ?: field.value)
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                field.label,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Spacer(Modifier.height(2.dp))
                                            Text(
                                                displayVal.ifBlank { "—" },
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                            )
                                        }
                                    }
                                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }

                // 3. 动态表单交互分组
                if (editableGroups.isEmpty() && readonlySummaryFields.isEmpty()) {
                    item(key = "empty_schema") {
                        EmptyStateCard(
                            icon = AppIcons.EventNote,
                            title = "该表单暂不支持直接填写",
                            message = if (form.fallbackUrl.isNotBlank()) {
                                "可尝试刷新重试，或在浏览器中打开学校页面办理。"
                            } else {
                                "暂未获取到可填写项目，请下拉刷新重试。"
                            },
                            actionLabel = if (form.fallbackUrl.isNotBlank()) "在浏览器中打开" else "重新加载",
                            onAction = {
                                if (form.fallbackUrl.isNotBlank()) {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(form.fallbackUrl)))
                                    }
                                } else {
                                    viewModel.loadForm()
                                }
                            },
                        )
                    }
                } else {
                    editableGroups.forEachIndexed { idx, group ->
                        if (!group.sectionTitle.isNullOrBlank()) {
                            item(key = "sec_$idx") {
                                ExpressiveSectionHeader(title = group.sectionTitle)
                            }
                        }
                        item(key = "group_$idx") {
                            BentoCard(modifier = Modifier.fillMaxWidth()) {
                                group.fields.forEachIndexed { fIdx, field ->
                                    if (fIdx > 0) Spacer(Modifier.height(12.dp))
                                    NativeBpmFieldControl(
                                        field = field,
                                        value = state.fieldValues[field.key] ?: field.value,
                                        isError = field.key in state.validationErrors,
                                        onValueChange = { viewModel.updateField(field.key, it) },
                                        onOpenSelectSheet = { pickerSelectField = field },
                                        onOpenDatePicker = { dateField = field },
                                        onOpenTimePicker = { timeOnlyField = field },
                                    )
                                }
                            }
                        }
                    }
                }

                // 4. 审批节点与审批人选择（若 BPM 返回）
                if (form.approvers.isNotEmpty()) {
                    item(key = "approvers") {
                        BentoCard(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                "审批环节",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.height(8.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                form.approvers.forEach { option ->
                                    val selected = state.selectedApprover?.nodeId == option.nodeId &&
                                        state.selectedApprover?.userId == option.userId
                                    FilterChip(
                                        selected = selected,
                                        onClick = { viewModel.selectApprover(option) },
                                        label = { Text(option.displayLabel) },
                                        leadingIcon = if (selected) {
                                            { MorphIcon(AppIcons.Check, contentDescription = null, size = 16.dp) }
                                        } else {
                                            null
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                // 5. 备注与主提交按钮
                if (form.hasSchemaFields || form.hasCapabilityBlockers || !submissionAudit?.blockers.isNullOrEmpty()) {
                    item(key = "submit_card") {
                        BentoCard(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "备注（选填）",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(6.dp))
                            HyperCompactTextField(
                                value = state.remark,
                                onValueChange = viewModel::updateRemark,
                                placeholder = "给审批老师的补充说明",
                                singleLine = true,
                            )
                            Spacer(Modifier.height(14.dp))
                            val submitBlockers = submissionAudit?.blockers.orEmpty()
                            val submitMissingLabels = submissionAudit?.missingRequired
                                ?.map { it.label.ifBlank { it.key } }
                                .orEmpty()
                            val submitIssues = when {
                                submitBlockers.isNotEmpty() -> submitBlockers
                                dateRangeIssue != null -> listOf(dateRangeIssue)
                                submitMissingLabels.isNotEmpty() -> listOf(
                                    "请先填写必填项：${submitMissingLabels.take(5).joinToString("、")}",
                                )
                                else -> emptyList()
                            }
                            if (submitIssues.isNotEmpty()) {
                                Surface(
                                    shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        Text(
                                            text = when {
                                                submitBlockers.isNotEmpty() -> "暂不能提交，请先处理以下问题："
                                                dateRangeIssue != null -> "时间范围有误："
                                                else -> "还有必填项未填写："
                                            },
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        submitIssues.forEach { reason ->
                                            Text(
                                                text = "• $reason",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onErrorContainer,
                                            )
                                        }
                                    }
                                }
                                Spacer(Modifier.height(10.dp))
                            }
                            Button(
                                onClick = {
                                    val blockers = submissionAudit?.blockers.orEmpty()
                                    val rangeIssue = dateRangeIssue
                                    if (blockers.isNotEmpty()) {
                                        scope.launch { snackbar.showSnackbar(blockers.first()) }
                                    } else if (rangeIssue != null) {
                                        scope.launch { snackbar.showSnackbar(rangeIssue) }
                                    } else {
                                        viewModel.submit { missingLabels ->
                                            scope.launch {
                                                snackbar.showSnackbar(
                                                    "请先填写：${missingLabels.take(3).joinToString("、")}",
                                                )
                                            }
                                        }
                                    }
                                },
                                enabled = !state.submitting && !state.loading && dateRangeIssue == null && submitIssues.isEmpty(),
                                shape = CorporateButtonShape,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (state.submitting) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("正在提交…")
                                } else {
                                    MorphIcon(
                                        AppIcons.Send,
                                        contentDescription = null,
                                        size = 18.dp,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(if (isStandardLeave) "提交请假" else "提交申请")
                                }
                            }
                        }
                    }
                }

                item(key = "bottom_space") { Spacer(Modifier.height(16.dp)) }
            }
        }
                }
            }
        }
    }

    // 下拉选项 ModalBottomSheet
    pickerSelectField?.let { field ->
        val currentVal = state.fieldValues[field.key] ?: field.value
        ModalBottomSheet(onDismissRequest = { pickerSelectField = null }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "选择${field.label}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                )
                HorizontalDivider()
                field.options.forEach { opt ->
                    val selected = currentVal == opt.value || currentVal == opt.label
                    ListItem(
                        headlineContent = { Text(opt.label) },
                        trailingContent = if (selected) {
                            {
                                MorphIcon(
                                    AppIcons.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    size = 20.dp,
                                )
                            }
                        } else {
                            null
                        },
                        modifier = Modifier.clickable {
                            viewModel.updateField(field.key, opt.value)
                            pickerSelectField = null
                        },
                    )
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }

    // 原生日期选择 Dialog（DATE 或 DATETIME 第一步）
    dateField?.let { field ->
        val existing = state.fieldValues[field.key] ?: field.value
        val initialMillis = remember(existing) {
            parseInitialDateMillis(existing)
        }
        val pickerState = rememberDatePickerState(initialSelectedDateMillis = initialMillis)
        DatePickerDialog(
            onDismissRequest = { dateField = null },
            confirmButton = {
                TextButton(
                    onClick = {
                        val millis = pickerState.selectedDateMillis
                        if (millis != null) {
                            val localDate = Instant.ofEpochMilli(millis)
                                .atZone(ZoneOffset.UTC)
                                .toLocalDate()
                            if (field.kind == BpmFieldKind.DATETIME) {
                                pendingDateTimeDate = field to localDate
                            } else {
                                viewModel.updateField(field.key, localDate.format(DateTimeFormatter.ISO_LOCAL_DATE))
                            }
                        }
                        dateField = null
                    },
                ) {
                    Text(if (field.kind == BpmFieldKind.DATETIME) "下一步：选时间" else "确定")
                }
            },
            dismissButton = {
                TextButton(onClick = { dateField = null }) { Text("取消") }
            },
        ) {
            DatePicker(state = pickerState)
        }
    }

    // 原生时间选择 Dialog（DATETIME 第二步 或 TIME）
    val activeTimeTarget: Pair<BpmField, LocalDate?>? = pendingDateTimeDate?.let { it.first to it.second }
        ?: timeOnlyField?.let { it to null }
    activeTimeTarget?.let { (field, chosenDate) ->
        val existing = state.fieldValues[field.key] ?: field.value
        val (initHour, initMin) = remember(existing) { parseInitialTime(existing) }
        val timeState = rememberTimePickerState(
            initialHour = initHour,
            initialMinute = initMin,
            is24Hour = true,
        )
        AlertDialog(
            onDismissRequest = {
                pendingDateTimeDate = null
                timeOnlyField = null
            },
            title = { Text("选择${field.label}时间") },
            text = {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    TimePicker(state = timeState)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val timeText = "%02d:%02d".format(timeState.hour, timeState.minute)
                        val needSeconds = field.dateFormat.contains("ss", ignoreCase = true)
                        val formatted = if (chosenDate != null) {
                            val d = chosenDate.format(DateTimeFormatter.ISO_LOCAL_DATE)
                            if (needSeconds) "$d $timeText:00" else "$d $timeText"
                        } else {
                            if (needSeconds) "$timeText:00" else timeText
                        }
                        viewModel.updateField(field.key, formatted)
                        pendingDateTimeDate = null
                        timeOnlyField = null
                    },
                ) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingDateTimeDate = null
                        timeOnlyField = null
                    },
                ) {
                    Text("取消")
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NativeBpmFieldControl(
    field: BpmField,
    value: String,
    isError: Boolean,
    onValueChange: (String) -> Unit,
    onOpenSelectSheet: () -> Unit,
    onOpenDatePicker: () -> Unit,
    onOpenTimePicker: () -> Unit,
) {
    val labelWithMark = if (field.required) "${field.label} *" else field.label

    when (field.kind) {
        BpmFieldKind.TEXT -> {
            val isPhone = field.label.contains("电话") || field.label.contains("手机") ||
                field.label.contains("联系") || field.key.lowercase().let { it.contains("phone") || it.contains("tel") || it.contains("dh") }
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = labelWithMark,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(5.dp))
                HyperCompactTextField(
                    value = value,
                    onValueChange = onValueChange,
                    placeholder = field.placeholder.ifBlank {
                        when {
                            isPhone -> "输入 11 位手机号"
                            field.label.any { it in '\u4E00'..'\u9FFF' } -> "填写${field.label}"
                            else -> "请填写"
                        }
                    },
                    leadingIcon = if (isPhone) AppIcons.Call else null,
                    singleLine = true,
                    isError = isError,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (isPhone) KeyboardType.Phone else KeyboardType.Text,
                    ),
                )
                if (isError) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "请填写${field.label}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }
        }

        BpmFieldKind.NUMBER -> {
            val isDays = field.label.contains("天") || field.key.lowercase().let { it.contains("day") || it.contains("ts") }
            val haptics = LocalHapticFeedback.current
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = labelWithMark,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (isDays) {
                        Text(
                            text = "选起止时间自动计算",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                if (isDays) {
                    val parsedDays = value.trim().toDoubleOrNull()
                    val canDecrement = (parsedDays ?: 0.0) > 0.5
                    val canIncrement = (parsedDays ?: 0.0) < 365.0
                    val minusInteraction = remember { MutableInteractionSource() }
                    val plusInteraction = remember { MutableInteractionSource() }

                    // 第一行：44dp 澎湃步进器（−） + 44dp 独立宽敞居中数字输入条 + 步进器（+）
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val base = parsedDays ?: 1.0
                                val next = (base - 0.5).coerceAtLeast(0.5)
                                onValueChange(formatStepDays(next))
                            },
                            enabled = canDecrement,
                            shape = RoundedCornerShape(AppRadii.Control),
                            color = if (canDecrement) {
                                MaterialTheme.colorScheme.surfaceContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.5f)
                            },
                            interactionSource = minusInteraction,
                            modifier = Modifier
                                .size(44.dp)
                                .hyperSpringPress(minusInteraction),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Box(
                                    modifier = Modifier
                                        .width(13.dp)
                                        .height(2.dp)
                                        .clip(RoundedCornerShape(AppRadii.Pill))
                                        .background(
                                            if (canDecrement) {
                                                MaterialTheme.colorScheme.onSurface
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                            },
                                        ),
                                )
                            }
                        }

                        HyperCompactTextField(
                            value = value,
                            onValueChange = { raw -> onValueChange(sanitizeLeaveNumberInput(raw)) },
                            placeholder = field.placeholder.ifBlank { "如 1 或 0.5" },
                            singleLine = true,
                            isError = isError,
                            textAlign = TextAlign.Center,
                            textStyle = MaterialTheme.typography.titleMedium.tabular().copy(
                                fontWeight = FontWeight.Bold,
                            ),
                            suffixText = "天",
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f),
                        )

                        Surface(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val base = parsedDays ?: 0.0
                                val next = (base + 0.5).coerceAtMost(365.0)
                                onValueChange(formatStepDays(next))
                            },
                            enabled = canIncrement,
                            shape = RoundedCornerShape(AppRadii.Control),
                            color = if (canIncrement) {
                                MaterialTheme.colorScheme.surfaceContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.5f)
                            },
                            interactionSource = plusInteraction,
                            modifier = Modifier
                                .size(44.dp)
                                .hyperSpringPress(plusInteraction),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                MorphIcon(
                                    icon = AppIcons.Add,
                                    contentDescription = "增加0.5天",
                                    tint = if (canIncrement) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                    },
                                    size = 19.dp,
                                    interactionSource = plusInteraction,
                                )
                            }
                        }
                    }

                    if (isError) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "请填写${field.label}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }

                    // 第二行：独立快捷天数胶囊行，不再挤压输入框
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf("0.5", "1", "1.5", "2", "3").forEach { preset ->
                            val presetVal = preset.toDouble()
                            val selected = parsedDays != null && kotlin.math.abs(parsedDays - presetVal) < 0.001
                            val chipInteraction = remember { MutableInteractionSource() }
                            Surface(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onValueChange(preset)
                                },
                                shape = RoundedCornerShape(AppRadii.Pill),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                        .opaqueCardColor(MaterialTheme.colorScheme.surface)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                contentColor = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                tonalElevation = 0.dp,
                                shadowElevation = if (selected) AppElevation.ControlFocused else AppElevation.Card,
                                interactionSource = chipInteraction,
                                modifier = Modifier.hyperSpringPress(chipInteraction, pressedScale = 0.94f),
                            ) {
                                Text(
                                    text = "${preset}天",
                                    style = MaterialTheme.typography.labelMedium.tabular(),
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                } else {
                    HyperCompactTextField(
                        value = value,
                        onValueChange = { raw -> onValueChange(sanitizeLeaveNumberInput(raw)) },
                        placeholder = field.placeholder.ifBlank { "请输入数字" },
                        singleLine = true,
                        isError = isError,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                    if (isError) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "请填写${field.label}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }
            }
        }

        BpmFieldKind.MULTILINE -> {
            val isReason = field.label.contains("事由") || field.label.contains("原因") || field.label.contains("理由")
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = labelWithMark,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (isReason) {
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        listOf("家中有事需回家处理", "身体不适前往医院就诊", "参加校外竞赛/活动公假", "办理个人重要证件").forEach { tpl ->
                            AssistChip(
                                onClick = { onValueChange(tpl) },
                                label = { Text(tpl, style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                // 澎湃紧凑多行：默认 1 行起步（44dp），字多时平滑撑高至最多 4 行
                HyperCompactTextField(
                    value = value,
                    onValueChange = onValueChange,
                    placeholder = field.placeholder.ifBlank { "请简明说明${field.label}…" },
                    singleLine = false,
                    minLines = 1,
                    maxLines = 4,
                    isError = isError,
                )
                if (isError) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "请填写${field.label}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }
        }

        BpmFieldKind.SELECT -> {
            when {
                field.options.isEmpty() -> {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = labelWithMark,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(5.dp))
                        HyperCompactTextField(
                            value = value,
                            onValueChange = onValueChange,
                            placeholder = field.placeholder.ifBlank { "请输入${field.label}" },
                            singleLine = true,
                            isError = isError,
                        )
                        if (isError) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "请填写${field.label}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                    }
                }

                field.options.size <= 4 -> {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = labelWithMark,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(6.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            field.options.forEach { opt ->
                                val selected = value == opt.value || value == opt.label
                                FilterChip(
                                    selected = selected,
                                    onClick = { onValueChange(opt.value) },
                                    label = { Text(opt.label) },
                                    leadingIcon = if (selected) {
                                        { MorphIcon(AppIcons.Check, contentDescription = null, size = 16.dp) }
                                    } else {
                                        null
                                    },
                                )
                            }
                        }
                        if (isError) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "请选择${field.label}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }

                else -> {
                    val display = resolveDisplayValue(field, value)
                    PickerFieldBox(
                        label = labelWithMark,
                        valueText = display,
                        placeholder = field.placeholder.ifBlank { "点击选择${field.label}" },
                        isError = isError,
                        leadingIcon = null,
                        trailingIcon = AppIcons.ExpandMore,
                        onClick = onOpenSelectSheet,
                        onClear = if (value.isNotBlank()) ({ onValueChange("") }) else null,
                    )
                }
            }
        }

        BpmFieldKind.MULTI_SELECT -> {
            if (field.options.isEmpty()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = labelWithMark,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(5.dp))
                    HyperCompactTextField(
                        value = value,
                        onValueChange = onValueChange,
                        placeholder = field.placeholder.ifBlank { "请输入${field.label}" },
                        singleLine = true,
                        isError = isError,
                    )
                }
            } else {
                val chosen = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = labelWithMark,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        field.options.forEach { opt ->
                            val selected = opt.value in chosen || opt.label in chosen
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    val next = chosen.toMutableSet()
                                    if (selected) {
                                        next.remove(opt.value)
                                        next.remove(opt.label)
                                    } else {
                                        next.add(opt.value)
                                    }
                                    onValueChange(next.joinToString(","))
                                },
                                label = { Text(opt.label) },
                                leadingIcon = if (selected) {
                                    { MorphIcon(AppIcons.Check, contentDescription = null, size = 16.dp) }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                }
            }
        }

        BpmFieldKind.DATE, BpmFieldKind.DATETIME -> {
            PickerFieldBox(
                label = labelWithMark,
                valueText = value,
                placeholder = field.placeholder.ifBlank {
                    if (field.kind == BpmFieldKind.DATETIME) "点击选择日期与时间" else "点击选择日期"
                },
                isError = isError,
                leadingIcon = AppIcons.CalendarMonth,
                trailingIcon = AppIcons.ExpandMore,
                onClick = onOpenDatePicker,
                onClear = if (value.isNotBlank()) ({ onValueChange("") }) else null,
            )
        }

        BpmFieldKind.TIME -> {
            PickerFieldBox(
                label = labelWithMark,
                valueText = value,
                placeholder = field.placeholder.ifBlank { "点击选择时间" },
                isError = isError,
                leadingIcon = AppIcons.Schedule,
                trailingIcon = AppIcons.ExpandMore,
                onClick = onOpenTimePicker,
                onClear = if (value.isNotBlank()) ({ onValueChange("") }) else null,
            )
        }

        BpmFieldKind.SWITCH -> {
            val checked = value.equals("true", ignoreCase = true) || value == "1" || value == "是"
            Surface(
                shape = RoundedCornerShape(AppRadii.Nested),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = labelWithMark,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = if (checked) "当前选择：是" else "当前选择：否",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = checked,
                        onCheckedChange = { on ->
                            val encoded = when {
                                field.value == "是" || field.value == "否" -> if (on) "是" else "否"
                                field.value == "1" || field.value == "0" -> if (on) "1" else "0"
                                else -> if (on) "true" else "false"
                            }
                            onValueChange(encoded)
                        },
                    )
                }
            }
        }

        BpmFieldKind.UNSUPPORTED -> {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            field.label,
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Text(
                            "此项为${field.componentType.ifBlank { "暂不支持的表单组件" }}，当前版本无法在此填写或上传；为避免漏交数据，已禁止提交。请前往学校网页端完成办理。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        BpmFieldKind.READONLY, BpmFieldKind.SECTION -> Unit
    }
}

@Composable
private fun HyperCompactTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 4,
    textAlign: TextAlign = TextAlign.Start,
    textStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyMedium,
    leadingIcon: MorphGlyph? = null,
    suffixText: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    var focused by remember { mutableStateOf(false) }
    val reduceMotion = rememberReduceMotion()
    // 聚焦/错误态的背景色与投影属于即时反馈，统一走 ≤90ms 的 feedbackSpec。
    val bgColor by animateColorAsState(
        targetValue = when {
            isError -> MaterialTheme.colorScheme.errorContainer
            focused -> MaterialTheme.colorScheme.primaryContainer
            else -> MaterialTheme.colorScheme.surfaceContainer
        },
        animationSpec = if (reduceMotion) snap() else AppMotion.feedbackSpec(),
        label = "compact_input_bg",
    )
    val lift by animateDpAsState(
        targetValue = when {
            isError || focused -> AppElevation.ControlFocused
            else -> AppElevation.Card
        },
        animationSpec = if (reduceMotion) snap() else AppMotion.feedbackSpec(),
        label = "compact_input_lift",
    )

    // Miuix 柔灰圆润输入框：用集合色与动态投影表达聚焦/错误，不绘制描边。
    Surface(
        modifier = modifier
            .fillMaxWidth()
            // 输入内容撑高布局属于常规入场变化，保留原布局行为，仅统一时长与曲线。
            .animateContentSize(animationSpec = if (reduceMotion) snap() else AppMotion.enterSpec()),
        shape = RoundedCornerShape(AppRadii.Control),
        color = bgColor,
        contentColor = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp,
        shadowElevation = lift,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
        ) {
            if (leadingIcon != null) {
                MorphIcon(
                    icon = leadingIcon,
                    contentDescription = null,
                    tint = if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    size = 18.dp,
                    modifier = Modifier.padding(top = if (singleLine) 0.dp else 2.dp),
                )
                Spacer(Modifier.width(10.dp))
            }
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = when (textAlign) {
                    TextAlign.Center -> Alignment.Center
                    TextAlign.End -> Alignment.CenterEnd
                    else -> if (singleLine) Alignment.CenterStart else Alignment.TopStart
                },
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = textStyle.copy(textAlign = textAlign).tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = singleLine,
                    minLines = if (singleLine) 1 else minLines,
                    maxLines = if (singleLine) 1 else maxLines,
                    textStyle = textStyle.tabular().copy(
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = textAlign,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = keyboardOptions,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focused = it.isFocused },
                )
            }
            if (!suffixText.isNullOrBlank()) {
                Spacer(Modifier.width(6.dp))
                Text(
                    text = suffixText,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PickerFieldBox(
    label: String,
    valueText: String,
    placeholder: String,
    isError: Boolean,
    leadingIcon: MorphGlyph?,
    trailingIcon: MorphGlyph,
    onClick: () -> Unit,
    onClear: (() -> Unit)?,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        Surface(
            shape = RoundedCornerShape(AppRadii.Control),
            color = if (isError) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            },
            tonalElevation = 0.dp,
            shadowElevation = if (isError) AppElevation.ControlFocused else AppElevation.Card,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(AppRadii.Control))
                .clickable(onClick = onClick),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (leadingIcon != null) {
                    MorphIcon(
                        leadingIcon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        size = 18.dp,
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Text(
                    text = valueText.ifBlank { placeholder },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (valueText.isNotBlank()) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                IconButton(
                    onClick = { onClear?.invoke() ?: onClick() },
                    modifier = Modifier.size(28.dp),
                ) {
                    MorphIcon(
                        icon = if (onClear != null) AppIcons.Close else trailingIcon,
                        contentDescription = if (onClear != null) "清空" else null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        size = if (onClear != null) 16.dp else 20.dp,
                    )
                }
            }
        }
        if (isError) {
            Spacer(Modifier.height(4.dp))
            Text(
                "此项为必填项",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

private fun buildEditableGroups(fields: List<BpmField>): List<FormGroup> {
    val result = mutableListOf<FormGroup>()
    var currentTitle: String? = null
    val bucket = mutableListOf<BpmField>()

    fun flush() {
        if (bucket.isNotEmpty()) {
            result += FormGroup(currentTitle, bucket.toList())
            bucket.clear()
        }
    }

    for (field in fields) {
        when (field.kind) {
            BpmFieldKind.SECTION -> {
                flush()
                currentTitle = field.label
            }
            BpmFieldKind.READONLY -> Unit
            else -> bucket += field
        }
    }
    flush()
    return result
}

private fun resolveDisplayValue(field: BpmField, raw: String): String {
    if (raw.isBlank()) return ""
    return field.options.firstOrNull { it.value == raw }?.label ?: raw
}

private fun sanitizeLeaveNumberInput(raw: String): String {
    val sb = StringBuilder()
    var seenDot = false
    var decimals = 0
    for (ch in raw) {
        when {
            ch in '0'..'9' -> {
                if (!seenDot || decimals < 2) {
                    sb.append(ch)
                    if (seenDot) decimals++
                }
            }
            (ch == '.' || ch == '。') && !seenDot -> {
                if (sb.isEmpty()) sb.append('0')
                sb.append('.')
                seenDot = true
            }
        }
    }
    return sb.toString().take(8)
}

private fun formatStepDays(value: Double): String {
    val snapped = kotlin.math.round(value * 2.0) / 2.0
    return if (snapped % 1.0 == 0.0) {
        snapped.toInt().toString()
    } else {
        "%.1f".format(snapped)
    }
}

private fun computeLeaveDays(startRaw: String, endRaw: String): String? {
    val dateRe = Regex("""(\d{4}-\d{2}-\d{2})""")
    val sDateStr = dateRe.find(startRaw)?.groupValues?.get(1) ?: return null
    val eDateStr = dateRe.find(endRaw)?.groupValues?.get(1) ?: return null
    val sDate = runCatching { LocalDate.parse(sDateStr) }.getOrNull() ?: return null
    val eDate = runCatching { LocalDate.parse(eDateStr) }.getOrNull() ?: return null
    if (eDate.isBefore(sDate)) return null
    val timeRe = Regex("""(\d{1,2}):(\d{2})""")
    val sTime = timeRe.find(startRaw)?.let { m ->
        runCatching { LocalTime.of(m.groupValues[1].toInt(), m.groupValues[2].toInt()) }.getOrNull()
    }
    val eTime = timeRe.find(endRaw)?.let { m ->
        runCatching { LocalTime.of(m.groupValues[1].toInt(), m.groupValues[2].toInt()) }.getOrNull()
    }
    val days = if (sTime != null && eTime != null) {
        val hours = java.time.Duration.between(sDate.atTime(sTime), eDate.atTime(eTime)).toMinutes() / 60.0
        if (hours <= 0.0) return null
        val rawDays = hours / 24.0
        when {
            rawDays <= 0.5 -> 0.5
            else -> kotlin.math.ceil(rawDays * 2.0) / 2.0
        }
    } else {
        (java.time.temporal.ChronoUnit.DAYS.between(sDate, eDate) + 1L).toDouble()
    }
    return if (days % 1.0 == 0.0) days.toInt().toString() else "%.1f".format(days)
}

/**
 * 起止日期/时间都存在但无法推算出正数假期的唯一合法情形是：同一天纯日期（算 1 天）。
 * 其余 null 都是无效范围：结束早于开始，或带时刻时结束不晚于开始。
 */
internal fun leaveDateRangeIssue(form: BpmLeaveForm, values: Map<String, String>): String? {
    val rangeKinds = setOf(BpmFieldKind.DATE, BpmFieldKind.DATETIME)
    val startField = form.fields.firstOrNull {
        it.isEditable && it.kind in rangeKinds &&
            (it.label.contains("开始") || it.label.contains("离校") || it.key.lowercase().contains("ks") || it.key.lowercase().contains("start"))
    } ?: return null
    val endField = form.fields.firstOrNull {
        it.isEditable && it.kind in rangeKinds && it.key != startField.key &&
            (it.label.contains("结束") || it.label.contains("返校") || it.key.lowercase().contains("js") || it.key.lowercase().contains("end"))
    } ?: return null
    val sVal = values[startField.key].orEmpty()
    val eVal = values[endField.key].orEmpty()
    if (sVal.isBlank() || eVal.isBlank()) return null
    if (computeLeaveDays(sVal, eVal) != null) return null
    return "开始、结束时间无效：结束时间必须晚于开始时间，请重新选择。"
}

private fun parseInitialDateMillis(raw: String): Long? {
    val datePart = Regex("""(\d{4})-(\d{1,2})-(\d{1,2})""").find(raw) ?: return null
    val y = datePart.groupValues[1].toIntOrNull() ?: return null
    val m = datePart.groupValues[2].toIntOrNull() ?: return null
    val d = datePart.groupValues[3].toIntOrNull() ?: return null
    return runCatching {
        LocalDate.of(y, m, d).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    }.getOrNull()
}

private fun parseInitialTime(raw: String): Pair<Int, Int> {
    val match = Regex("""(\d{1,2}):(\d{1,2})""").find(raw)
    if (match != null) {
        val h = match.groupValues[1].toIntOrNull()?.coerceIn(0, 23)
        val m = match.groupValues[2].toIntOrNull()?.coerceIn(0, 59)
        if (h != null && m != null) return h to m
    }
    val now = LocalTime.now()
    return now.hour to now.minute
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AffairsTrackerTab(
    state: LeaveUiState,
    onOpenLogin: (AuthKind) -> Unit,
    onSelectTab: (AffairTab) -> Unit,
    onRefresh: () -> Job?,
    onLoadFlow: (PortalAffairItem) -> Unit,
    onSwitchToApply: () -> Unit,
) {
    val reduceMotion = rememberReduceMotion()
    HyperPullToRefreshBox(
        onRefreshJob = { if (state.casConnected) onRefresh() else null },
        enabled = state.casConnected,
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!state.casConnected) {
                item(key = "affairs_unauth") {
                    EmptyStateCard(
                        icon = AppIcons.EventNote,
                        title = "登录校园账号查看进度",
                        message = "登录后可查看我的申请、待办和审批节点。",
                        actionLabel = "登录校园账号",
                        onAction = { onOpenLogin(AuthKind.CAS) },
                    )
                }
                return@LazyColumn
            }

            item(key = "affair_tabs") {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AffairTab.entries.forEach { tab ->
                        FilterChip(
                            selected = state.affairTab == tab,
                            onClick = { onSelectTab(tab) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }

            if (state.affairsUpdatedAt > 0L || state.affairs.isNotEmpty()) {
                item(key = "affair_meta") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (state.affairsUpdatedAt > 0L) {
                            FreshnessBadge(updatedAtMillis = state.affairsUpdatedAt)
                        }
                        StatusPill(
                            text = "${state.affairTab.label} ${state.affairs.size} 项",
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }

            if (state.requiresLogin) {
                item(key = "affair_relogin") {
                    ErrorStateCard(
                        title = "门户登录状态已失效",
                        message = state.affairsError ?: "请重新连接统一身份认证以拉取审批进度。",
                        primaryLabel = "重新连接",
                        onPrimary = { onOpenLogin(AuthKind.CAS) },
                    )
                }
            } else if (!state.affairsError.isNullOrBlank()) {
                item(key = "affair_err") {
                    ErrorStateCard(
                        title = "获取审批列表未成功",
                        message = state.affairsError.orEmpty(),
                        primaryLabel = "重试",
                        onPrimary = { onRefresh() },
                    )
                }
            }

            if (state.affairsLoading && state.affairs.isEmpty()) {
                item(key = "affair_skeleton") { SkeletonListItems(count = 4) }
            } else if (state.affairs.isEmpty()) {
                item(key = "affair_empty") {
                    EmptyStateCard(
                        icon = AppIcons.EventNote,
                        title = "暂无「${state.affairTab.label}」记录",
                        message = if (state.affairTab == AffairTab.APPLY) {
                            "提交后的申请会显示在这里，点击可查看审批进度。"
                        } else {
                            "暂无相关记录，可下拉刷新。"
                        },
                        actionLabel = if (state.affairTab == AffairTab.APPLY) "去填写" else "刷新",
                        onAction = if (state.affairTab == AffairTab.APPLY) {
                            { onSwitchToApply() }
                        } else {
                            { onRefresh() }
                        },
                    )
                }
            } else {
                items(
                    items = state.affairs,
                    key = { "${it.tab.name}_${it.id}_${it.title}" },
                ) { item ->
                    AffairItemCard(
                        item = item,
                        steps = state.flowStepsByItemId[item.id],
                        loadingFlow = item.id in state.loadingFlowIds,
                        emptyFlow = item.id in state.emptyFlowIds,
                        flowError = state.flowErrorsByItemId[item.id],
                        onExpand = { onLoadFlow(item) },
                        // 申请卡片：入场/退出与排序落位全部走 AppMotion；减弱动效时关闭条目动画。
                        modifier = if (reduceMotion) {
                            Modifier
                        } else {
                            Modifier.animateItem(
                                fadeInSpec = AppMotion.enterSpec<Float>(),
                                placementSpec = AppMotion.settleSpec<IntOffset>(),
                                fadeOutSpec = AppMotion.exitSpec<Float>(),
                            )
                        },
                    )
                }
            }

            item(key = "affairs_bottom") { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun AffairItemCard(
    item: PortalAffairItem,
    steps: List<PortalFlowStep>?,
    loadingFlow: Boolean,
    emptyFlow: Boolean,
    flowError: String?,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember(item.id) { mutableStateOf(false) }
    val reduceMotion = rememberReduceMotion()

    val statusStyle = when {
        item.status.contains("退回") || item.status.contains("驳回") || item.status.contains("撤回") ->
            MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        item.status.contains("办结") || item.status.contains("通过") || item.status.contains("完成") ->
            MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        else ->
            MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
    }

    BentoCard(
        modifier = modifier.fillMaxWidth(),
        onClick = {
            expanded = !expanded
            if (expanded) onExpand()
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val metaParts = buildList {
                    if (item.category.isNotBlank()) add(item.category)
                    if (item.currentNode.isNotBlank()) add("当前：${item.currentNode}")
                    if (item.handler.isNotBlank()) add("处理人：${item.handler}")
                }
                if (metaParts.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = metaParts.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            StatusPill(
                text = item.status.ifBlank { item.tab.label },
                containerColor = statusStyle.first,
                contentColor = statusStyle.second,
            )
        }

        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = item.timeText.ifBlank { "点击查看审批流转记录" },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (expanded) "收起进度" else "审批轨迹",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
            )
            MorphIcon(
                icon = if (expanded) AppIcons.ExpandLess else AppIcons.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                size = 18.dp,
            )
        }

        // 审批轨迹是卡片内的小面积展开内容，保持常规 300ms 入场/退出；大面积面板才用 largePanelEnter。
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(animationSpec = if (reduceMotion) snap<Float>() else AppMotion.enterSpec<Float>()) +
                expandVertically(animationSpec = if (reduceMotion) snap<IntSize>() else AppMotion.enterSpec<IntSize>()),
            exit = fadeOut(animationSpec = if (reduceMotion) snap<Float>() else AppMotion.exitSpec<Float>()) +
                shrinkVertically(animationSpec = if (reduceMotion) snap<IntSize>() else AppMotion.exitSpec<IntSize>()),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
            ) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Spacer(Modifier.height(10.dp))
                when {
                    loadingFlow -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(
                                "正在拉取审批流转轨迹…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    !steps.isNullOrEmpty() -> {
                        steps.forEachIndexed { idx, step ->
                            val isLatest = idx == steps.lastIndex
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.width(18.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .padding(top = 4.dp)
                                            .size(if (isLatest) 10.dp else 8.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (isLatest) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.outlineVariant
                                                },
                                            ),
                                    )
                                    if (!isLatest) {
                                        Box(
                                            modifier = Modifier
                                                .width(2.dp)
                                                .height(26.dp)
                                                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                                        )
                                    }
                                }
                                Spacer(Modifier.width(8.dp))
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(bottom = if (isLatest) 0.dp else 10.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = step.nodeName,
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = if (isLatest) FontWeight.Bold else FontWeight.Medium,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (step.action.isNotBlank()) {
                                            Text(
                                                text = step.action,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                    val sub = listOf(step.operator, step.timeText)
                                        .filter { it.isNotBlank() }
                                        .joinToString(" · ")
                                    if (sub.isNotBlank()) {
                                        Text(
                                            text = sub,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (step.comment.isNotBlank()) {
                                        Text(
                                            text = "意见：${step.comment}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    emptyFlow -> {
                        Text(
                            text = "暂无更细流转记录，当前状态：${item.currentNode.ifBlank { item.status.ifBlank { "办理中" } }}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    flowError != null -> {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "审批流转记录加载失败：$flowError",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            TextButton(
                                onClick = onExpand,
                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                            ) {
                                Text("重试加载", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}
