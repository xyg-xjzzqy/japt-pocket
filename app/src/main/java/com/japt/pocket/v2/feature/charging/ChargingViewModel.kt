package com.japt.pocket.v2.feature.charging

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.domain.charging.ChargingException
import com.japt.pocket.v2.domain.charging.ChargingGateway
import com.japt.pocket.v2.domain.charging.ChargingLocationSource
import com.japt.pocket.v2.domain.charging.ChargingOutletStatus
import com.japt.pocket.v2.domain.charging.ChargingSliderAnswer
import com.japt.pocket.v2.domain.charging.ChargingSliderCaptcha
import com.japt.pocket.v2.domain.charging.ChargingStation
import com.japt.pocket.v2.domain.charging.GeoPoint
import com.japt.pocket.v2.domain.charging.OutletAvailability
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ChargingLoginState(
    val visible: Boolean = false,
    val notice: String? = null,
    val captcha: ChargingSliderCaptcha? = null,
    val captchaLoading: Boolean = false,
    val captchaError: String? = null,
    val sliderVerifying: Boolean = false,
    /** 本次滑块已人工验证通过；短信发送后消费掉票据，但验证通过状态仍用于提示与重发判定。 */
    val sliderVerified: Boolean = false,
    val sliderToken: String? = null,
    val sliderError: String? = null,
    val sendingSms: Boolean = false,
    val smsCooldownSeconds: Int = 0,
    val smsMessage: String? = null,
    val smsError: String? = null,
    val loggingIn: Boolean = false,
    val loginError: String? = null,
)

enum class ChargingWriteKind { START, STOP }

/** 一条已经提交但尚未被官方插座状态确认的写指令；它跨弹层关闭保留。 */
data class PendingChargingAction(
    val kind: ChargingWriteKind,
    val outletNo: String,
    val stationId: Long,
    val recordId: Long? = null,
    val accepted: Boolean,
    val message: String,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val recheckCount: Int = 0,
) {
    fun canUnlockManually(nowMillis: Long = System.currentTimeMillis()): Boolean =
        recheckCount >= 1 || (nowMillis - createdAtMillis) >= 60_000L
}

data class ChargingUiState(
    val stations: List<ChargingStation> = emptyList(),
    val total: Int = 0,
    val page: Int = 1,
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val loadingMore: Boolean = false,
    val loadingMoreFailed: Boolean = false,
    val locating: Boolean = false,
    val error: String? = null,
    val locationMessage: String? = null,
    val usingMyLocation: Boolean = false,
    val lastUpdatedAt: Long? = null,
    val selectedStation: ChargingStation? = null,
    val outlets: List<ChargingOutletStatus> = emptyList(),
    val outletsLoading: Boolean = false,
    val outletsRefreshing: Boolean = false,
    val outletsError: String? = null,
    val outletsUpdatedAt: Long? = null,
    val loggedIn: Boolean = false,
    val accountMobile: String? = null,
    val accountBalanceYuan: Double? = null,
    val accountCouponBalanceYuan: Double? = null,
    val accountLoading: Boolean = false,
    val accountError: String? = null,
    val accountUpdatedAt: Long? = null,
    val login: ChargingLoginState = ChargingLoginState(),
    val startingOutletNo: String? = null,
    val stoppingRecordId: Long? = null,
    val actionMessage: String? = null,
    val actionError: String? = null,
    val pendingAction: PendingChargingAction? = null,
    val recheckingPending: Boolean = false,
) {
    val canLoadMore: Boolean
        get() = stations.isNotEmpty() && stations.size < total && !loadingMore && !loading && !refreshing

    /** 启动/停止写请求是否仍在进行；这一状态属于整个页面，不随插座弹层关闭或切换而失效。 */
    val actionBusy: Boolean
        get() = startingOutletNo != null || stoppingRecordId != null

    /** 写请求在途或结果未被可靠状态确认时，一律禁止再次启动/停止。 */
    val actionLocked: Boolean
        get() = actionBusy || pendingAction != null
}

@HiltViewModel
class ChargingViewModel @Inject constructor(
    private val repository: ChargingGateway,
    private val locationProvider: ChargingLocationSource,
) : ViewModel() {

    private val hasSavedSession = repository.hasSession()
    private val _state = MutableStateFlow(
        ChargingUiState(
            loggedIn = hasSavedSession,
            accountMobile = repository.savedMobile().takeIf { hasSavedSession },
            accountLoading = hasSavedSession,
        )
    )
    val state: StateFlow<ChargingUiState> = _state.asStateFlow()

    /** 未授权或暂未定位时默认展示吉安职业技术学院校园附近，不要求用户先开放定位。 */
    private var queryLocation: GeoPoint = CAMPUS_CENTER_WGS84
    private var nearbyGeneration = 0
    private var outletGeneration = 0
    private var accountGeneration = 0
    private var captchaGeneration = 0
    private var writeGeneration = 0
    private var rechargeReturnPending = false
    private var smsCooldownJob: Job? = null

    init {
        reloadNearby(showFullLoading = true)
        if (hasSavedSession) loadAccount()
    }

    fun refresh() {
        val current = _state.value
        if (current.loading || current.refreshing) return
        reloadNearby(showFullLoading = current.stations.isEmpty())
    }

    /** 从官方小程序或其它应用回到页面时，仅补刷超过 30 秒的列表、余额和进行中的插座。 */
    fun refreshIfStale() {
        val now = System.currentTimeMillis()
        val current = _state.value
        if (current.stations.isNotEmpty() && !current.loading && !current.refreshing) {
            current.lastUpdatedAt?.let { updatedAt ->
                if (now - updatedAt >= AUTO_REFRESH_MS) reloadNearby(showFullLoading = false)
            }
        }
        if (!current.loggedIn) {
            rechargeReturnPending = false
        } else if (!current.accountLoading) {
            val balanceAge = current.accountUpdatedAt?.let { now - it } ?: Long.MAX_VALUE
            if (rechargeReturnPending || balanceAge >= AUTO_REFRESH_MS) {
                loadAccount(forRecharge = rechargeReturnPending)
            }
        }
        val station = current.selectedStation
        if (station != null && current.outlets.isNotEmpty() && !current.outletsLoading &&
            !current.outletsRefreshing && !current.actionBusy
        ) {
            current.outletsUpdatedAt?.let { updatedAt ->
                if (now - updatedAt >= AUTO_REFRESH_MS) forceReloadOutlets(station.id)
            }
        }
    }

    fun useMyLocation() {
        if (!locationProvider.hasPermission()) {
            _state.update { it.copy(locationMessage = "尚未获得位置权限，当前仍展示吉职校园附近电站") }
            return
        }
        if (_state.value.locating) return
        viewModelScope.launch {
            _state.update { it.copy(locating = true, locationMessage = null) }
            val point = try {
                locationProvider.currentLocation()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (point == null) {
                _state.update {
                    it.copy(
                        locating = false,
                        locationMessage = "暂时无法获取当前位置，继续展示吉职校园附近电站",
                    )
                }
                return@launch
            }
            queryLocation = point
            _state.update {
                it.copy(
                    locating = false,
                    usingMyLocation = true,
                    locationMessage = null,
                )
            }
            reloadNearby(showFullLoading = _state.value.stations.isEmpty())
        }
    }

    fun onLocationPermissionDenied() {
        _state.update {
            it.copy(
                locating = false,
                locationMessage = "未获得位置权限，当前展示吉职校园附近电站；可在系统设置中允许定位后重试",
            )
        }
    }

    fun useCampusLocation() {
        if (!_state.value.usingMyLocation) return
        queryLocation = CAMPUS_CENTER_WGS84
        _state.update {
            it.copy(
                usingMyLocation = false,
                locationMessage = null,
            )
        }
        reloadNearby(showFullLoading = false)
    }

    fun loadMore() {
        val current = _state.value
        if (!current.canLoadMore) return
        val generation = nearbyGeneration
        val nextPage = current.page + 1
        _state.update { it.copy(loadingMore = true, loadingMoreFailed = false, error = null) }
        viewModelScope.launch {
            try {
                val result = repository.nearby(
                    locationWgs84 = queryLocation,
                    page = nextPage,
                    pageSize = PAGE_SIZE,
                )
                if (generation != nearbyGeneration) return@launch
                _state.update { state ->
                    val merged = (state.stations + result.stations).distinctBy { it.id }
                    state.copy(
                        stations = merged,
                        total = if (result.stations.isEmpty()) merged.size else maxOf(result.total, merged.size),
                        page = nextPage,
                        loadingMore = false,
                        loadingMoreFailed = false,
                        lastUpdatedAt = System.currentTimeMillis(),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != nearbyGeneration) return@launch
                _state.update {
                    it.copy(
                        loadingMore = false,
                        loadingMoreFailed = true,
                        error = e.userMessage(),
                    )
                }
            }
        }
    }

    fun openStation(station: ChargingStation) {
        // 写操作进行中禁止切换电站，避免把正在提交的订单结果藏到另一个弹层的上下文里。
        if (_state.value.actionBusy) return
        val generation = ++outletGeneration
        _state.update {
            it.copy(
                selectedStation = station,
                outlets = emptyList(),
                outletsLoading = true,
                outletsRefreshing = false,
                outletsError = null,
                outletsUpdatedAt = null,
            )
        }
        viewModelScope.launch {
            fetchOutlets(generation, station.id, initial = true)
        }
    }

    fun refreshOutlets() {
        val current = _state.value
        val station = current.selectedStation ?: return
        if (current.outletsLoading || current.outletsRefreshing ||
            current.startingOutletNo != null || current.stoppingRecordId != null
        ) return
        val generation = ++outletGeneration
        _state.update { it.copy(outletsRefreshing = true, outletsError = null) }
        viewModelScope.launch {
            fetchOutlets(generation, station.id, initial = false)
        }
    }

    fun closeStation() {
        outletGeneration++
        _state.update {
            it.copy(
                selectedStation = null,
                outlets = emptyList(),
                outletsLoading = false,
                outletsRefreshing = false,
                outletsError = null,
                outletsUpdatedAt = null,
            )
        }
    }

    fun refreshAccount() {
        val current = _state.value
        if (!current.loggedIn || current.accountLoading) return
        loadAccount()
    }

    /** 已打开官方充值小程序；下次回到前台必须重查余额，不能被 30 秒新鲜度窗口跳过。 */
    fun onRechargeOpened() {
        if (_state.value.loggedIn) rechargeReturnPending = true
    }

    /** 弹层关闭后仍可主动查询待确认写指令的官方插座状态；只读，不重放启动或停止。 */
    fun recheckPendingAction() {
        val current = _state.value
        val pending = current.pendingAction ?: return
        if (!current.loggedIn || current.outletsLoading || current.outletsRefreshing || current.recheckingPending) return
        val generation = writeGeneration
        val sessionEpoch = repository.currentSessionEpoch()
        _state.update { it.copy(recheckingPending = true, actionError = null) }
        viewModelScope.launch {
            try {
                val outlets = repository.loadOutletStatuses(pending.stationId)
                if (generation != writeGeneration || !_state.value.loggedIn || repository.currentSessionEpoch() != sessionEpoch) return@launch
                var wasResolved = false
                _state.update { state ->
                    val matched = outlets.firstOrNull { it.outletNo == pending.outletNo }
                    val updatedOutlets = if (state.selectedStation?.id == pending.stationId) outlets else state.outlets
                    val base = state.copy(
                        outlets = updatedOutlets,
                        recheckingPending = false,
                    )
                    val next = if (matched == null) base else resolvePending(base, pending.stationId, listOf(matched))
                    wasResolved = next.pendingAction == null
                    if (wasResolved) {
                        next.copy(actionMessage = "已同步最新插座状态，操作已解锁")
                    } else {
                        val bumped = next.pendingAction?.let { it.copy(recheckCount = it.recheckCount + 1) }
                        next.copy(
                            pendingAction = bumped,
                            actionMessage = "插座状态暂未变更；如现场确认已结束/未启动，可点击「手动解锁」",
                        )
                    }
                }
                if (wasResolved && _state.value.loggedIn) loadAccount()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != writeGeneration) return@launch
                if (e is ChargingException && e.authExpired) {
                    _state.update { it.copy(recheckingPending = false) }
                    expireAuth(e.userMessage())
                } else {
                    _state.update { state ->
                        val bumped = state.pendingAction?.let { it.copy(recheckCount = it.recheckCount + 1) }
                        state.copy(
                            recheckingPending = false,
                            pendingAction = bumped,
                            actionError = "查询充电结果失败：${e.userMessage()}",
                        )
                    }
                }
            }
        }
    }

    /** 防止设备掉线或异常中断导致全局写锁永久死锁：核对至少一次或超过 60 秒后允许用户手动解除锁定。 */
    fun dismissPendingActionManually() {
        val pending = _state.value.pendingAction ?: return
        if (!pending.canUnlockManually()) return
        _state.update {
            it.copy(
                pendingAction = null,
                recheckingPending = false,
                actionMessage = "已手动解除待确认锁定，请以现场插座实际状态为准",
            )
        }
        if (_state.value.loggedIn) loadAccount()
    }

    fun openLogin() {
        if (_state.value.loggedIn) return
        startLogin(notice = null)
    }

    fun dismissLogin() {
        if (_state.value.login.loggingIn) return
        captchaGeneration++
        _state.update {
            it.copy(
                login = it.login.copy(
                    visible = false,
                    notice = null,
                    captcha = null,
                    captchaLoading = false,
                    captchaError = null,
                    sliderVerifying = false,
                    sliderVerified = false,
                    sliderToken = null,
                    sliderError = null,
                    sendingSms = false,
                    smsMessage = null,
                    smsError = null,
                    loginError = null,
                )
            )
        }
    }

    fun refreshCaptcha() {
        refreshCaptchaInternal(keepSliderError = false)
    }

    /**
     * 提交用户亲自完成的滑块轨迹。这里只验证人与轨迹，绝不自动求解拼图或绕过验证码。
     */
    fun verifySlider(answer: ChargingSliderAnswer) {
        val current = _state.value.login
        if (!current.visible || current.sliderVerifying || current.loggingIn) return
        if (current.captcha == null || current.captcha.id != answer.captcha.id) return
        if (answer.points.size < 2) {
            _state.update { it.copy(login = it.login.copy(sliderError = "请按住拼图向右滑动，对齐缺口后松手")) }
            return
        }
        val generation = captchaGeneration
        _state.update {
            it.copy(
                login = it.login.copy(
                    sliderVerifying = true,
                    sliderVerified = false,
                    sliderToken = null,
                    sliderError = null,
                )
            )
        }
        viewModelScope.launch {
            try {
                val token = repository.verifySlider(answer)
                if (generation != captchaGeneration || !_state.value.login.visible) return@launch
                _state.update {
                    it.copy(
                        login = it.login.copy(
                            sliderVerifying = false,
                            sliderVerified = true,
                            sliderToken = token,
                            sliderError = null,
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != captchaGeneration) return@launch
                _state.update {
                    it.copy(
                        login = it.login.copy(
                            sliderVerifying = false,
                            sliderVerified = false,
                            sliderToken = null,
                            sliderError = e.userMessage(),
                        )
                    )
                }
                // 官方验证失败后票据即失效，立即换一张新图，但保留失败原因供用户看到。
                refreshCaptchaInternal(keepSliderError = true)
            }
        }
    }

    fun requestSmsCode(mobile: String) {
        val normalized = mobile.trim()
        val current = _state.value.login
        if (current.sendingSms || current.loggingIn || current.sliderVerifying) return
        if (!normalized.matches(MOBILE_REGEX)) {
            _state.update { it.copy(login = it.login.copy(smsError = "请输入正确的 11 位手机号")) }
            return
        }
        if (current.smsCooldownSeconds > 0) return
        val sliderToken = current.sliderToken
        if (sliderToken.isNullOrBlank()) {
            if (current.smsMessage != null && current.sliderVerified) {
                // 短信已发送且冷却结束，只有用户主动重发时才重新要求人工滑块，绝不在发送成功后自动换图。
                refreshCaptchaInternal(keepSliderError = false)
                return
            }
            _state.update { it.copy(login = it.login.copy(smsError = "请先按住滑块完成拼图验证")) }
            return
        }
        val generation = captchaGeneration
        _state.update {
            it.copy(
                login = it.login.copy(
                    sendingSms = true,
                    smsError = null,
                    smsMessage = null,
                    loginError = null,
                )
            )
        }
        viewModelScope.launch {
            try {
                val message = repository.sendSmsCode(normalized, sliderToken)
                if (generation != captchaGeneration || !_state.value.login.visible) return@launch
                _state.update {
                    it.copy(
                        login = it.login.copy(
                            sendingSms = false,
                            smsCooldownSeconds = SMS_COOLDOWN_SECONDS,
                            smsMessage = message,
                            smsError = null,
                            sliderToken = null,
                            captcha = null,
                        )
                    )
                }
                startSmsCooldown()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != captchaGeneration || !_state.value.login.visible) return@launch
                _state.update {
                    it.copy(
                        login = it.login.copy(
                            sendingSms = false,
                            smsError = e.userMessage(),
                        )
                    )
                }
            }
        }
    }

    fun loginWithSms(mobile: String, code: String) {
        val normalizedMobile = mobile.trim()
        val normalizedCode = code.trim()
        val current = _state.value.login
        if (current.loggingIn || current.sendingSms || current.sliderVerifying) return
        if (!normalizedMobile.matches(MOBILE_REGEX)) {
            _state.update { it.copy(login = it.login.copy(loginError = "请输入正确的 11 位手机号")) }
            return
        }
        if (normalizedCode.isBlank()) {
            _state.update { it.copy(login = it.login.copy(loginError = "请输入短信验证码")) }
            return
        }
        _state.update {
            it.copy(login = it.login.copy(loggingIn = true, loginError = null, smsError = null))
        }
        viewModelScope.launch {
            try {
                val account = repository.loginWithSms(normalizedMobile, normalizedCode)
                captchaGeneration++
                writeGeneration++
                outletGeneration++
                rechargeReturnPending = false
                smsCooldownJob?.cancel()
                _state.update {
                    it.copy(
                        loggedIn = true,
                        accountMobile = account.mobile?.takeIf { value -> value.isNotBlank() } ?: normalizedMobile,
                        accountBalanceYuan = account.balanceYuan,
                        accountCouponBalanceYuan = account.couponBalanceYuan,
                        accountLoading = true,
                        accountError = null,
                        accountUpdatedAt = null,
                        outlets = emptyList(),
                        outletsUpdatedAt = null,
                        outletsError = null,
                        login = ChargingLoginState(),
                        actionMessage = null,
                        actionError = null,
                        startingOutletNo = null,
                        stoppingRecordId = null,
                        pendingAction = null,
                        recheckingPending = false,
                    )
                }
                loadAccount()
                reloadOutletsAfterSessionChange()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        login = it.login.copy(
                            loggingIn = false,
                            loginError = e.userMessage(),
                        )
                    )
                }
            }
        }
    }

    fun logout() {
        if (!_state.value.loggedIn) return
        accountGeneration++
        writeGeneration++
        outletGeneration++
        rechargeReturnPending = false
        repository.clearSession()
        _state.update {
            it.copy(
                loggedIn = false,
                accountMobile = null,
                accountBalanceYuan = null,
                accountCouponBalanceYuan = null,
                accountLoading = false,
                accountError = null,
                accountUpdatedAt = null,
                outlets = emptyList(),
                outletsUpdatedAt = null,
                outletsError = null,
                actionMessage = null,
                actionError = null,
                startingOutletNo = null,
                stoppingRecordId = null,
                pendingAction = null,
                recheckingPending = false,
            )
        }
        reloadOutletsAfterSessionChange()
    }

    /** 确认框只携带插座编号，确认时从最新界面状态取行，绝不提交弹窗打开时的旧快照。 */
    fun confirmStartCharging(outletNo: String) {
        val current = _state.value
        val outlet = current.outlets.firstOrNull { it.outletNo == outletNo }
        if (outlet == null) {
            _state.update { it.copy(actionError = "插座状态已变化，请刷新后重试") }
            return
        }
        startCharging(outlet)
    }

    fun confirmStopCharging(outletNo: String) {
        val current = _state.value
        val outlet = current.outlets.firstOrNull { it.outletNo == outletNo }
        if (outlet == null) {
            _state.update { it.copy(actionError = "未确认这是当前账号的充电订单，请刷新插座状态后再试") }
            return
        }
        stopCharging(outlet)
    }

    /** 仅在用户二次确认后调用；不会自动重试，避免误启动或重复计费。 */
    fun startCharging(outlet: ChargingOutletStatus) {
        val current = _state.value
        if (!current.loggedIn) {
            startLogin(notice = "登录闪开账号后即可启动充电")
            return
        }
        if (current.actionLocked) return
        val selected = current.selectedStation
        val latest = selected?.let { station -> current.outlets.firstOrNull { it.outletNo == outlet.outletNo } }
        if (latest == null || latest != outlet) {
            _state.update { it.copy(actionError = "插座状态已变化，请刷新后重试") }
            return
        }
        if (outlet.availability != OutletAvailability.AVAILABLE || outlet.hardwareOnline != true ||
            outlet.recordId != null
        ) {
            _state.update { it.copy(actionError = "该插座当前不是空闲可用状态，请刷新后重试") }
            return
        }
        // 作废确认期间可能恰好返回的旧轮询，同时清掉刷新标记，避免写操作完成后被误判为仍在刷新。
        // 写结果归属不使用 outletGeneration：弹层关闭/切换只会改变展示，绝不能丢掉真实写入结果。
        outletGeneration++
        val stationId = selected.id
        val epoch = writeGeneration
        val sessionEpoch = repository.currentSessionEpoch()
        val requestLocation = selected.locationWgs84 ?: queryLocation
        _state.update {
            it.copy(
                startingOutletNo = outlet.outletNo,
                outletsLoading = false,
                outletsRefreshing = false,
                actionMessage = null,
                actionError = null,
            )
        }
        viewModelScope.launch {
            try {
                val result = repository.startCharging(
                    outlet = outlet,
                    locationWgs84 = requestLocation,
                    sessionEpoch = sessionEpoch,
                )
                if (epoch != writeGeneration || !_state.value.loggedIn) return@launch
                val message = result.message.ifBlank { "已发送启动指令，请确认插座状态" }
                _state.update {
                    it.copy(
                        startingOutletNo = null,
                        actionMessage = message,
                        actionError = null,
                        pendingAction = PendingChargingAction(
                            kind = ChargingWriteKind.START,
                            outletNo = outlet.outletNo,
                            stationId = stationId,
                            accepted = true,
                            message = message,
                        ),
                    )
                }
                refreshAfterChargingAction(stationId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch != writeGeneration || !_state.value.loggedIn) return@launch
                if (e is ChargingException && e.authExpired) {
                    _state.update { it.copy(startingOutletNo = null, actionError = null) }
                    expireAuth(e.userMessage())
                    return@launch
                } else {
                    val message = e.userMessage()
                    _state.update {
                        it.copy(
                            startingOutletNo = null,
                            actionError = message,
                            pendingAction = PendingChargingAction(
                                kind = ChargingWriteKind.START,
                                outletNo = outlet.outletNo,
                                stationId = stationId,
                                accepted = false,
                                message = message,
                            ),
                        )
                    }
                }
                refreshAfterChargingAction(stationId)
            }
        }
    }

    /** 仅对官方返回 currentUser=true 且带有效 recordId 的订单可用；不会自动重试。 */
    fun stopCharging(outlet: ChargingOutletStatus) {
        val current = _state.value
        if (!current.loggedIn) {
            startLogin(notice = "登录闪开账号后即可停止自己的充电")
            return
        }
        if (current.actionLocked) return
        val selected = current.selectedStation
        val latest = selected?.let { station -> current.outlets.firstOrNull { it.outletNo == outlet.outletNo } }
        val recordId = outlet.recordId
        if (latest == null || latest != outlet || outlet.availability != OutletAvailability.OCCUPIED ||
            outlet.hardwareOnline != true || !outlet.isCurrentUserCharging ||
            recordId == null || recordId <= 0L
        ) {
            _state.update { it.copy(actionError = "未确认这是当前账号的充电订单，请刷新插座状态后再试") }
            return
        }
        // 与启动共用同一套页面级单飞/反馈归属，不再因弹层代次变化丢弃停止结果。
        outletGeneration++
        val stationId = selected.id
        val epoch = writeGeneration
        val sessionEpoch = repository.currentSessionEpoch()
        _state.update {
            it.copy(
                stoppingRecordId = recordId,
                outletsLoading = false,
                outletsRefreshing = false,
                actionMessage = null,
                actionError = null,
            )
        }
        viewModelScope.launch {
            try {
                val result = repository.stopCharging(recordId, sessionEpoch)
                if (epoch != writeGeneration || !_state.value.loggedIn) return@launch
                val message = result.message.ifBlank { "已发送停止指令，请确认插座状态" }
                _state.update {
                    it.copy(
                        stoppingRecordId = null,
                        actionMessage = message,
                        actionError = null,
                        pendingAction = PendingChargingAction(
                            kind = ChargingWriteKind.STOP,
                            outletNo = outlet.outletNo,
                            stationId = stationId,
                            recordId = recordId,
                            accepted = true,
                            message = message,
                        ),
                    )
                }
                refreshAfterChargingAction(stationId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch != writeGeneration || !_state.value.loggedIn) return@launch
                if (e is ChargingException && e.authExpired) {
                    _state.update { it.copy(stoppingRecordId = null, actionError = null) }
                    expireAuth(e.userMessage())
                    return@launch
                } else {
                    val message = e.userMessage()
                    _state.update {
                        it.copy(
                            stoppingRecordId = null,
                            actionError = message,
                            pendingAction = PendingChargingAction(
                                kind = ChargingWriteKind.STOP,
                                outletNo = outlet.outletNo,
                                stationId = stationId,
                                recordId = recordId,
                                accepted = false,
                                message = message,
                            ),
                        )
                    }
                }
                refreshAfterChargingAction(stationId)
            }
        }
    }

    fun clearActionFeedback() {
        _state.update { it.copy(actionMessage = null, actionError = null) }
    }

    private fun startLogin(notice: String?) {
        _state.update {
            it.copy(
                login = it.login.copy(
                    visible = true,
                    notice = notice,
                    smsError = null,
                    loginError = null,
                    sliderError = null,
                    captchaError = null,
                )
            )
        }
        if (_state.value.login.captcha == null && !_state.value.login.captchaLoading) {
            refreshCaptchaInternal(keepSliderError = false)
        }
    }

    private fun refreshCaptchaInternal(keepSliderError: Boolean) {
        val current = _state.value.login
        if (!current.visible || current.captchaLoading || current.loggingIn) return
        if (!keepSliderError && current.sliderVerifying) return
        val generation = ++captchaGeneration
        _state.update {
            it.copy(
                login = it.login.copy(
                    captcha = null,
                    captchaLoading = true,
                    captchaError = null,
                    sliderToken = null,
                    sliderVerifying = false,
                    sliderVerified = false,
                    sliderError = if (keepSliderError) it.login.sliderError else null,
                    // 用户开始换图即代表放弃旧验证码请求；旧失败文案和旧发送提示不应继续挂在新的滑块下。
                    smsMessage = null,
                    smsError = null,
                )
            )
        }
        viewModelScope.launch {
            try {
                val captcha = repository.loadCaptcha()
                if (generation != captchaGeneration || !_state.value.login.visible) return@launch
                _state.update {
                    it.copy(
                        login = it.login.copy(
                            captcha = captcha,
                            captchaLoading = false,
                            captchaError = null,
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != captchaGeneration) return@launch
                _state.update {
                    it.copy(
                        login = it.login.copy(
                            captcha = null,
                            captchaLoading = false,
                            captchaError = e.userMessage(),
                        )
                    )
                }
            }
        }
    }

    private fun startSmsCooldown() {
        smsCooldownJob?.cancel()
        smsCooldownJob = viewModelScope.launch {
            while (_state.value.login.smsCooldownSeconds > 0) {
                delay(1_000L)
                _state.update {
                    val remaining = (it.login.smsCooldownSeconds - 1).coerceAtLeast(0)
                    it.copy(login = it.login.copy(smsCooldownSeconds = remaining))
                }
            }
        }
    }

    private fun loadAccount(forRecharge: Boolean = false) {
        if (!_state.value.loggedIn) return
        if (forRecharge) rechargeReturnPending = false
        val generation = ++accountGeneration
        _state.update { it.copy(accountLoading = true, accountError = null) }
        viewModelScope.launch {
            try {
                val account = repository.refreshAccount()
                if (generation != accountGeneration || !_state.value.loggedIn) return@launch
                val refreshAgainAfterRecharge = rechargeReturnPending
                rechargeReturnPending = false
                _state.update {
                    it.copy(
                        accountMobile = account.mobile?.takeIf { value -> value.isNotBlank() } ?: it.accountMobile,
                        accountBalanceYuan = account.balanceYuan,
                        accountCouponBalanceYuan = account.couponBalanceYuan,
                        accountLoading = false,
                        accountError = null,
                        accountUpdatedAt = System.currentTimeMillis(),
                    )
                }
                if (refreshAgainAfterRecharge && _state.value.loggedIn) loadAccount(forRecharge = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != accountGeneration) return@launch
                if (e is ChargingException && e.authExpired) {
                    expireAuth(e.userMessage())
                } else {
                    if (forRecharge) rechargeReturnPending = true
                    _state.update {
                        it.copy(
                            accountLoading = false,
                            accountError = e.userMessage(),
                        )
                    }
                }
            }
        }
    }

    private fun expireAuth(message: String) {
        accountGeneration++
        captchaGeneration++
        writeGeneration++
        outletGeneration++
        rechargeReturnPending = false
        repository.clearSession()
        smsCooldownJob?.cancel()
        _state.update {
            it.copy(
                loggedIn = false,
                accountMobile = null,
                accountBalanceYuan = null,
                accountCouponBalanceYuan = null,
                accountLoading = false,
                accountError = null,
                accountUpdatedAt = null,
                outlets = emptyList(),
                outletsUpdatedAt = null,
                outletsError = null,
                actionMessage = null,
                actionError = null,
                startingOutletNo = null,
                stoppingRecordId = null,
                pendingAction = null,
                recheckingPending = false,
                login = ChargingLoginState(visible = true, notice = message),
            )
        }
        refreshCaptchaInternal(keepSliderError = false)
    }

    private fun reloadOutletsAfterSessionChange() {
        val station = _state.value.selectedStation ?: return
        forceReloadOutlets(station.id)
    }

    private fun forceReloadOutlets(stationId: Long) {
        val initial = _state.value.outlets.isEmpty()
        val generation = ++outletGeneration
        _state.update {
            it.copy(
                outletsLoading = initial,
                outletsRefreshing = !initial,
                outletsError = null,
            )
        }
        viewModelScope.launch { fetchOutlets(generation, stationId, initial = initial) }
    }

    /** 写请求返回后无论成功失败都消费 busy、刷新对应视图；弹层已关闭时至少刷新站点列表。 */
    private fun refreshAfterChargingAction(stationId: Long?) {
        val selected = _state.value.selectedStation
        if (selected != null && (stationId == null || selected.id == stationId)) {
            forceReloadOutlets(selected.id)
        } else {
            reloadNearby(showFullLoading = false)
        }
    }

    private fun reloadNearby(showFullLoading: Boolean) {
        val generation = ++nearbyGeneration
        _state.update {
            it.copy(
                loading = showFullLoading,
                refreshing = !showFullLoading,
                loadingMore = false,
                loadingMoreFailed = false,
                error = null,
            )
        }
        viewModelScope.launch {
            try {
                val result = repository.nearby(
                    locationWgs84 = queryLocation,
                    page = 1,
                    pageSize = PAGE_SIZE,
                )
                if (generation != nearbyGeneration) return@launch
                _state.update {
                    it.copy(
                        stations = result.stations,
                        total = maxOf(result.total, result.stations.size),
                        page = 1,
                        loading = false,
                        refreshing = false,
                        error = null,
                        lastUpdatedAt = System.currentTimeMillis(),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != nearbyGeneration) return@launch
                _state.update {
                    it.copy(
                        loading = false,
                        refreshing = false,
                        error = e.userMessage(),
                    )
                }
            }
        }
    }

    private suspend fun fetchOutlets(generation: Int, stationId: Long, initial: Boolean) {
        val capturedSessionEpoch = repository.currentSessionEpoch()
        try {
            val outlets = repository.loadOutletStatuses(stationId)
            if (generation != outletGeneration || repository.currentSessionEpoch() != capturedSessionEpoch) return
            var pendingResolved = false
            _state.update { state ->
                val hadPending = state.pendingAction != null
                val updated = state.copy(
                    outlets = outlets,
                    outletsLoading = false,
                    outletsRefreshing = false,
                    outletsError = null,
                    outletsUpdatedAt = System.currentTimeMillis(),
                )
                val next = resolvePending(updated, stationId, outlets)
                pendingResolved = hadPending && next.pendingAction == null
                next
            }
            if (pendingResolved && _state.value.loggedIn) loadAccount()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (generation != outletGeneration || repository.currentSessionEpoch() != capturedSessionEpoch) return
            if (e is ChargingException && e.authExpired) expireAuth(e.userMessage())
            _state.update {
                it.copy(
                    outletsLoading = false,
                    outletsRefreshing = false,
                    outletsError = if (initial && it.outlets.isEmpty()) {
                        e.userMessage()
                    } else {
                        "刷新插座状态失败：${e.userMessage()}"
                    },
                )
            }
        }
    }

    /** 只有与待确认写指令匹配的新鲜、在线且明确的状态才能解除写锁。 */
    private fun resolvePending(
        state: ChargingUiState,
        stationId: Long,
        outlets: List<ChargingOutletStatus>,
    ): ChargingUiState {
        val pending = state.pendingAction ?: return state
        if (pending.stationId != stationId) return state
        val outlet = outlets.firstOrNull { it.outletNo == pending.outletNo } ?: return state
        if (outlet.hardwareOnline != true) return state
        val definitive = outlet.availability == OutletAvailability.AVAILABLE ||
            outlet.availability == OutletAvailability.OCCUPIED
        if (!definitive) return state
        val resolved = when {
            !pending.accepted -> true
            pending.kind == ChargingWriteKind.START -> outlet.availability == OutletAvailability.OCCUPIED
            else -> when (outlet.availability) {
                OutletAvailability.AVAILABLE -> outlet.recordId == null
                OutletAvailability.OCCUPIED -> outlet.recordId != pending.recordId
                else -> false
            }
        }
        return if (resolved) state.copy(pendingAction = null) else state
    }

    private fun Exception.userMessage(): String =
        (this as? ChargingException)?.message?.takeIf { it.isNotBlank() }
            ?: "闪开充电暂时不可用，请稍后重试"

    companion object {
        const val PAGE_SIZE = 30
        const val AUTO_REFRESH_MS = 30_000L
        const val OUTLET_POLL_MS = 15_000L
        const val SMS_COOLDOWN_SECONDS = 60
        private val MOBILE_REGEX = Regex("^1\\d{10}$")

        /** 吉安职业技术学院校园中心（WGS-84，来自 OpenStreetMap 公开地理数据）。 */
        val CAMPUS_CENTER_WGS84 = GeoPoint(latitude = 27.0974747, longitude = 114.9190854)
    }
}
