package com.japt.pocket.v2.feature.parcel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aggapp.core.model.Credential
import com.aggapp.core.model.ExpressItem
import com.aggapp.core.model.PickupCode
import com.aggapp.core.model.Platform
import com.japt.pocket.v2.data.widget.ParcelWidgetPublisher
import com.japt.pocket.v2.domain.parcel.ParcelAccountPolicy
import com.japt.pocket.v2.domain.parcel.ParcelCooldown
import com.japt.pocket.v2.domain.parcel.ParcelCountdown
import com.japt.pocket.v2.domain.parcel.ParcelErrorKind
import com.japt.pocket.v2.domain.parcel.ParcelErrorPolicy
import com.japt.pocket.v2.domain.parcel.ParcelFailure
import com.japt.pocket.v2.domain.parcel.ParcelFilter
import com.japt.pocket.v2.domain.parcel.ParcelMergePolicy
import com.japt.pocket.v2.domain.parcel.ParcelPickupPolicy
import com.japt.pocket.v2.domain.parcel.ParcelResult
import com.japt.pocket.v2.domain.parcel.ParcelTimeouts
import com.japt.pocket.v2.feature.parcel.data.ParcelRepository
import com.japt.pocket.v2.feature.parcel.data.SessionRepository
import com.japt.pocket.v2.feature.parcel.data.isUsableFor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlin.math.min

/**
 * 取快递页 ViewModel：只保留拼多多 / 淘宝 / 京东 / 顺丰（已剔除如意邻里）。
 *
 * 行为约定：
 * - 打开/恢复：只读本地凭据（SessionRepository.credentials），自动刷新“已登录且有列表能力”的平台；
 *   绝不自动发短信、不弹登录页、不自动调用 checkAlive/verifyAll。
 * - 手动 [refresh] 默认 force=true：跳过限频冷却立即重试；自动刷新 force=false 会尊重冷却。
 * - 按平台并发、每个平台完成即增量发布；新刷新/退出/换号会取消旧任务并用递增 generation 丢弃旧结果。
 * - 每平台错误独立；失败保留该平台旧列表与旧时间戳，只在卡片上显示错误；京东不显示空列表。
 * - 换号/退出某平台：立即清空该平台的列表、身份码、详情、取件码与旧任务，不影响其他平台。
 * - 不打印、不记录任何 token/cookie/手机号/验证码/平台原始响应。
 */
@HiltViewModel
class ParcelViewModel internal constructor(
    private val sessionStore: ParcelSessionStore,
    private val repository: ParcelRepository,
    /** 网络请求与解析使用的调度器；生产走 IO，单测沿用测试 Main 以便虚拟时间可控。 */
    private val workDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    /** 桌面小组件输出端口；单测默认 null，不产生 Android 组件副作用。 */
    private val widgetPublisher: ParcelWidgetPublisher? = null,
) : ViewModel() {

    @Inject
    constructor(
        sessionRepository: SessionRepository,
        repository: ParcelRepository,
        widgetPublisher: ParcelWidgetPublisher,
    ) : this(
        RealParcelSessionStore(sessionRepository),
        repository,
        Dispatchers.IO,
        widgetPublisher,
    )

    private val _state = MutableStateFlow(ParcelUiState().reduced())
    /** 不可变 UI 状态（唯一真相）。 */
    val state: StateFlow<ParcelUiState> = _state.asStateFlow()

    /** [state] 的别名，方便 UI 按 uiState 命名收集。 */
    val uiState: StateFlow<ParcelUiState> get() = state

    /** 可替换时钟（毫秒），单测注入虚拟时间；生产用系统墙钟。 */
    internal var clock: () -> Long = { System.currentTimeMillis() }

    private val messageSeq = AtomicLong(0L)

    /** 每个平台独立的刷新 generation：平台退出/换号只作废该平台，不影响其他平台在途结果。 */
    private val platformGeneration = mutableMapOf<Platform, Long>()
    private val platformJobs = mutableMapOf<Platform, Job>()

    private var lastCredentials: Map<Platform, Credential> = emptyMap()
    private var initialized = false

    private var detailGeneration = 0L
    private var detailJob: Job? = null
    private var detailPlatform: Platform? = null

    private var identityGeneration = 0L
    private var identityJob: Job? = null
    private var identityPlatform: Platform? = null

    private var pickupGeneration = 0L
    private var pickupJob: Job? = null
    private var pickupPlatform: Platform? = null

    private var cooldownUntil = 0L
    private var cooldownJob: Job? = null
    /** null 表示本次进程尚未做过健康检查（避免时钟起点为 0 的测试/单调时钟被误节流）。 */
    private var lastAliveCheckAt: Long? = null

    init {
        // 只读本地已保存凭据；restore 不发起任何网络请求。
        sessionStore.restore()
        viewModelScope.launch {
            sessionStore.credentials.collect { onCredentials(it) }
        }
        val publisher = widgetPublisher
        if (publisher != null) {
            viewModelScope.launch {
                _state.collect { state ->
                    ParcelWidgetSnapshots.build(state, clock())?.let { snapshot ->
                        // 每次发布都读取“当时”的账号代次；长生命周期 ViewModel 跨过一次换号后
                        // 仍须能发布新账号。读取代次与落盘之间若又换号，由 store 的 CAS 拒绝旧写入。
                        val generation = publisher.currentGeneration()
                        publisher.publish(snapshot.copy(accountGeneration = generation), generation)
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 公开操作
    // ---------------------------------------------------------------------

    /**
     * 刷新有列表能力的已登录平台（PDD/TAOBAO/SF；JD 无列表能力不参与）。
     * @param force true（默认，手动）：跳过限频冷却立即重试；false（自动）：处于冷却时跳过。
     */
    fun refresh(force: Boolean = true) {
        if (force) resetCooldown()
        val creds = sessionStore.credentials.value
        val targets = _state.value.listPlatformsLoggedIn.filter { p -> creds[p]?.isUsableFor(p) == true }
        startRefresh(targets, force)
    }

    /**
     * 回到快递页时调用：只补齐已经超过自动刷新间隔（30 秒）的已登录平台。
     * 首次加载/正在刷新/等待重新登录的平台不重复发起；限频冷却期内尊重冷却。
     * 这样从后台切回、买完单返回校园卡或重新登录其它平台后，不需要再手动点刷新。
     */
    fun refreshIfStale(maxAgeMillis: Long = AUTO_RESUME_MAX_AGE_MS) {
        val nowMs = clock()
        if (nowMs < cooldownUntil) return
        val creds = sessionStore.credentials.value
        val targets = Platform.entries.filter { platform ->
            val ps = _state.value.platforms[platform] ?: return@filter false
            val cred = creds[platform]
            ps.loggedIn && ps.supportsList && !ps.loading && !ps.needRelogin &&
                cred?.isUsableFor(platform) == true &&
                (ps.updatedAt?.let { nowMs - it >= maxAgeMillis } ?: true)
        }
        startRefresh(targets, force = false)
    }

    /** 切换列表过滤 tab（待取件 / 运输中 / 已签收 / 全部），立即生效且不触发网络。 */
    fun selectFilter(filter: ParcelFilter) {
        _state.update { it.copy(selectedFilter = filter).reduced() }
    }

    /**
     * 查看物流详情。JD 不支持 → 直接回退卡片摘要；顺丰/其它返回 null 或失败 → 回退摘要并给出友好说明；
     * 每次调用取消上一次详情任务，旧结果不会覆盖新弹窗。
     */
    fun loadDetail(item: ExpressItem) {
        cancelDetailWork()
        val gen = detailGeneration
        val platform = item.platform
        detailPlatform = platform
        _state.update { it.copy(detail = ParcelDetailUi(item = item, loading = true)) }

        val cred = sessionStore.credentials.value[platform]
        val cap = repository.capabilities(platform)
        if (cred == null || !cred.isUsableFor(platform)) {
            finishDetailFallback(item, ParcelErrorKind.NEED_RELOGIN)
            return
        }
        if (!cap.supportsDetail && !cap.detailIsBestEffort) {
            finishDetailFallback(item, ParcelErrorKind.UNSUPPORTED)
            return
        }
        detailJob = viewModelScope.launch {
            val result = try {
                withContext(workDispatcher) { repository.fetchDetail(platform, cred, item) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                ParcelResult.Failure(ParcelErrorPolicy.classify(platform, e))
            }
            if (gen != detailGeneration) return@launch
            if (sessionStore.credentials.value[platform]?.isUsableFor(platform) != true) return@launch
            when (result) {
                is ParcelResult.Success -> {
                    val detail = result.value
                    if (detail == null) {
                        finishDetailFallback(item, null)
                    } else {
                        detailPlatform = null
                        detailJob = null
                        _state.update {
                            it.copy(
                                detail = ParcelDetailUi(
                                    item = item,
                                    loading = false,
                                    detail = detail,
                                    fallbackToSummary = false,
                                    notice = null,
                                ),
                            )
                        }
                    }
                }
                is ParcelResult.Failure -> finishDetailFallback(item, result.error.kind)
            }
        }
    }

    /** 关闭详情弹窗并取消在途详情请求。 */
    fun dismissDetail() {
        cancelDetailWork()
        _state.update { it.copy(detail = null) }
    }

    /**
     * 获取身份码（四平台均支持）。取消上一个身份码任务；按 expireAt 协程安全倒计时，
     * 到期后清空码值并标记 expired=true，旧码的倒计时不会写入新码。
     */
    fun requestIdentityCode(platform: Platform) {
        cancelIdentityWork()
        val gen = identityGeneration
        identityPlatform = platform
        _state.update { it.copy(identityCode = ParcelIdentityUi(platform = platform, loading = true)) }

        val cred = sessionStore.credentials.value[platform]
        if (cred == null || !cred.isUsableFor(platform)) {
            failIdentity(gen, platform, ParcelErrorKind.NEED_RELOGIN)
            return
        }
        if (!repository.capabilities(platform).supportsIdentityCode) {
            failIdentity(gen, platform, ParcelErrorKind.UNSUPPORTED)
            return
        }
        identityJob = viewModelScope.launch {
            val result = try {
                withContext(workDispatcher) { repository.fetchIdentityCode(platform, cred) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                ParcelResult.Failure(ParcelErrorPolicy.classify(platform, e))
            }
            if (gen != identityGeneration) return@launch
            if (sessionStore.credentials.value[platform]?.isUsableFor(platform) != true) return@launch
            when (result) {
                is ParcelResult.Success -> {
                    val code = result.value
                    val expireAt = code.expireAt
                    val nowMs = clock()
                    val remaining = ParcelCountdown.remainingSeconds(expireAt, nowMs)
                    if (remaining == 0) {
                        identityJob = null
                        _state.update {
                            it.copy(
                                identityCode = ParcelIdentityUi(
                                    platform = platform,
                                    loading = false,
                                    code = null,
                                    expireAt = expireAt,
                                    remainingSeconds = 0,
                                    expired = true,
                                    error = IDENTITY_EXPIRED_TEXT,
                                ),
                            )
                        }
                        return@launch
                    }
                    // identityPlatform 在码展示/倒计时期间保持为当前平台，退出/换号时据此取消倒计时任务。
                    _state.update {
                        it.copy(
                            identityCode = ParcelIdentityUi(
                                platform = platform,
                                loading = false,
                                code = code,
                                expireAt = expireAt,
                                remainingSeconds = remaining,
                                expired = false,
                                error = null,
                            ),
                        )
                    }
                    if (expireAt != null) runIdentityCountdown(gen, platform, expireAt)
                }
                is ParcelResult.Failure -> failIdentity(gen, platform, result.error.kind, result.error.message)
            }
        }
    }

    /** 关闭身份码弹窗：取消倒计时并立即丢弃码值（不保留在状态中）。 */
    fun dismissIdentityCode() {
        cancelIdentityWork()
        _state.update { it.copy(identityCode = null) }
    }

    /**
     * 请求取件码：当前账号列表里已有可用取件码（含顺丰校园待取件直出）时先立即展示缓存，
     * 支持单查的平台仍在后台刷新；不支持单查但列表已有码的平台只展示只读缓存。无缓存时再调用平台查询。
     * 忽略调用方传入的旧 pickupCode，只信任当前平台列表，避免换号/旧弹窗把上一账号的码带进来。
     */
    fun requestPickupCode(item: ExpressItem) {
        cancelPickupWork()
        val gen = pickupGeneration
        val platform = item.platform
        pickupPlatform = platform

        val cred = sessionStore.credentials.value[platform]?.takeIf { it.isUsableFor(platform) }
        val target = canonicalPickupItem(item) ?: item
        // 未登录/凭据不可用时绝不展示任何缓存码，即使调用方仍持有旧卡片的 ExpressItem。
        // credentials 与已处理的 lastCredentials 也可能在切号瞬间短暂不同步：此时 _state 仍是旧账号的列表，
        // 必须等 onCredentials 清完旧状态后再读缓存，不能让旧账号的码闪现给新凭据。
        val cacheBelongsToCurrentCred = cred != null && lastCredentials[platform]?.let { processed ->
            ParcelAccountPolicy.sameAccount(platform, processed, cred)
        } == true
        val cached = if (cacheBelongsToCurrentCred) cachedPickupCode(target) else null
        _state.update {
            it.copy(
                pickupCode = ParcelPickupUi(
                    item = target,
                    loading = cached == null,
                    code = cached,
                    qrContent = null,
                    fromCache = cached != null,
                    notice = null,
                ),
            )
        }
        if (cred == null) {
            finishPickup(gen, item, null, ParcelErrorPolicy.message(ParcelErrorKind.NEED_RELOGIN, platform), ParcelErrorKind.NEED_RELOGIN)
            return
        }
        if (!cacheBelongsToCurrentCred) {
            // 账本尚未追上 credentials：等 onCredentials 清掉旧账号并触发新列表刷新，不用新凭据去查旧卡片。
            return
        }
        // 顺丰校园 MIMP 链路没有按运单号单查取件码的接口（取件码仅由列表直出）；
        // 若仍触发单查会返回 null 并清空列表里本已有效的取件码。
        val supportsSinglePickupQuery = repository.capabilities(platform).supportsPickupCode &&
            !(platform == Platform.SF && cred.extra["mimp"] == "1")
        if (!supportsSinglePickupQuery) {
            if (cached != null) {
                // 无单查接口时，列表码已是该平台能提供的全部信息，保持只读缓存展示。
                pickupPlatform = null
            } else if (platform == Platform.SF) {
                finishPickup(gen, target, null, PICKUP_NOT_FOUND_TEXT, null)
            } else {
                finishPickup(gen, target, null, ParcelErrorPolicy.pickupUnsupportedMessage(platform), ParcelErrorKind.UNSUPPORTED)
            }
            return
        }
        pickupJob = viewModelScope.launch {
            val result = try {
                withContext(workDispatcher) { repository.fetchPickupCode(platform, cred, target) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                ParcelResult.Failure(ParcelErrorPolicy.classify(platform, e))
            }
            if (gen != pickupGeneration) return@launch
            // 换号或退出后，即使旧请求刚返回也不能把旧账号的取件码写进新会话/已清理的弹窗。
            val currentCred = sessionStore.credentials.value[platform]
            if (currentCred == null || !currentCred.isUsableFor(platform) ||
                !ParcelAccountPolicy.sameAccount(platform, cred, currentCred)
            ) return@launch
            when (result) {
                is ParcelResult.Success -> {
                    val code = result.value
                    if (code == null) {
                        finishPickup(gen, target, null, PICKUP_NOT_FOUND_TEXT, null)
                    } else {
                        finishPickup(gen, target, code, null, null)
                    }
                }
                is ParcelResult.Failure -> finishPickup(gen, target, null, result.error.message, result.error.kind)
            }
        }
    }

    /** 关闭取件码弹窗并取消在途查询。 */
    fun dismissPickupCode() {
        cancelPickupWork()
        _state.update { it.copy(pickupCode = null) }
    }

    /** 消费一次性提示（Snackbar）。 */
    fun dismissMessage() {
        _state.update { it.copy(message = null) }
    }

    /**
     * 退出/清除某平台登录：调用 SessionRepository.clear，并立即清理该平台的数据、身份码、详情、取件码与旧任务。
     * 其他平台的数据与在途任务不受影响。
     */
    fun clearCredentials(platform: Platform) {
        sessionStore.clear(platform)
        cancelPlatformWork(platform)
        _state.update { wipePlatform(it, platform) }
    }

    /**
     * 手动会话健康检查（可选能力，仅显式调用；首页自动刷新绝不会触发）。
     * 默认 60 秒内最多检查一次；force=true 可跳过节流。检查失败（网络/解析）不会把账号误标为失效。
     */
    fun checkCredentialHealth(force: Boolean = false) {
        val nowMs = clock()
        val lastCheck = lastAliveCheckAt
        if (!force && lastCheck != null && nowMs - lastCheck < ALIVE_CHECK_MIN_INTERVAL_MS) return
        lastAliveCheckAt = nowMs
        val creds = sessionStore.credentials.value.filter { (p, c) -> c.isUsableFor(p) }
        if (creds.isEmpty()) return
        viewModelScope.launch {
            // 四平台各自指向不同域名，并发探活缩短健康检查总耗时。
            for ((platform, cred) in creds) {
                launch {
                    val result = try {
                        withContext(workDispatcher) { repository.checkAlive(platform, cred) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        ParcelResult.Failure(ParcelErrorPolicy.classify(platform, e))
                    }
                    // 检查期间已退出/换号则丢弃结论
                    if (sessionStore.credentials.value[platform] != cred) return@launch
                    when (result) {
                        is ParcelResult.Success -> setNeedRelogin(platform, !result.value)
                        is ParcelResult.Failure -> Unit
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 凭据变化：登录 / 退出 / 换号
    // ---------------------------------------------------------------------

    private fun onCredentials(credentials: Map<Platform, Credential>) {
        val previous = lastCredentials
        lastCredentials = credentials
        var next = _state.value
        val newlyLoggedIn = ArrayList<Platform>()
        val reauthenticated = ArrayList<Platform>()

        for (platform in Platform.entries) {
            val old = previous[platform]
            val new = credentials[platform]
            val oldUsable = old?.isUsableFor(platform) == true
            val newUsable = new?.isUsableFor(platform) == true

            when {
                !newUsable -> {
                    // 退出、凭据被清空或 token 为空：立即清空该平台数据与旧任务。
                    if (oldUsable || old != null || next.platforms[platform]?.loggedIn == true) {
                        cancelPlatformWork(platform)
                        next = wipePlatform(next, platform)
                    }
                }
                !oldUsable -> {
                    // 新登录（含首次恢复出本地凭据）：重置该平台状态并标记已登录。
                    next = next.withPlatform(platform) { platformState(platform, loggedIn = true) }
                    newlyLoggedIn.add(platform)
                }
                !ParcelAccountPolicy.sameAccount(platform, old!!, new!!) -> {
                    // 同平台换号：旧账号的列表/身份码/详情立刻作废，旧任务全部取消。
                    cancelPlatformWork(platform)
                    next = wipePlatform(next, platform)
                    next = next.withPlatform(platform) { platformState(platform, loggedIn = true) }
                    newlyLoggedIn.add(platform)
                }
                else -> {
                    // 同账号重新登录/续期：保留旧列表作为占位，但必须清除“登录失效”并立即重拉，
                    // 否则用户刚登录完仍看到旧错误，只能手动点右上角刷新。
                    val ps = next.platforms[platform]
                    val hadLoginFailure = ps?.needRelogin == true || ps?.error?.kind == ParcelErrorKind.NEED_RELOGIN
                    if (old != new || hadLoginFailure) {
                        if (hadLoginFailure) {
                            next = next.withPlatform(platform) { it.copy(needRelogin = false, error = null) }
                        }
                        reauthenticated.add(platform)
                    }
                }
            }
        }

        if (!initialized) {
            initialized = true
            _state.value = next.reduced().copy(initialized = true)
            // 打开/恢复：只自动刷新本地已登录且有列表能力的平台（不强制、不弹登录、不发短信）。
            val targets = _state.value.listPlatformsLoggedIn
                .filter { p -> credentials[p]?.isUsableFor(p) == true }
            if (targets.isNotEmpty()) startRefresh(targets, force = false)
        } else {
            _state.value = next.reduced().copy(initialized = true)
            // 运行期间的新登录/换号：仅为该平台触发一次自动刷新（若有列表能力）。
            for (platform in newlyLoggedIn) {
                val ps = _state.value.platforms[platform]
                if (ps?.loggedIn == true && ps.supportsList) startRefresh(listOf(platform), force = false)
            }
            // 同账号凭据更新（顺丰/淘宝等重新登录）不等 30 秒节流或限频冷却，立刻强制刷新。
            for (platform in reauthenticated) {
                val ps = _state.value.platforms[platform]
                if (ps?.loggedIn == true && ps.supportsList) startRefresh(listOf(platform), force = true)
            }
        }
    }

    // ---------------------------------------------------------------------
    // 列表刷新
    // ---------------------------------------------------------------------

    /**
     * 启动刷新：按平台并发（每平台一个独立 Job，先到先发布，互不阻塞），
     * 同一平台再次刷新会取消旧 Job 并递增该平台 generation，旧结果回写时直接丢弃。
     */
    private fun startRefresh(targets: List<Platform>, force: Boolean) {
        if (targets.isEmpty()) return
        for (platform in targets) {
            platformJobs.remove(platform)?.cancel()
        }
        val nowMs = clock()
        val creds = sessionStore.credentials.value
        val runnable = targets.filter { p ->
            creds[p]?.isUsableFor(p) == true && (force || nowMs >= cooldownUntil)
        }
        if (runnable.isEmpty()) {
            if (!force && nowMs < cooldownUntil) publishCooldownMessage(nowMs)
            return
        }
        _state.update { state ->
            var s = state
            for (platform in runnable) {
                s = s.withPlatform(platform) { it.copy(loading = true, error = null) }
            }
            s
        }
        for (platform in runnable) {
            val credential = creds.getValue(platform)
            val gen = nextPlatformGeneration(platform)
            platformJobs[platform] = viewModelScope.launch {
                val result = try {
                    withContext(workDispatcher) { repository.fetchExpressList(platform, credential) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    ParcelResult.Failure(ParcelErrorPolicy.classify(platform, e))
                }
                if (platformGeneration[platform] != gen) return@launch
                if (sessionStore.credentials.value[platform]?.isUsableFor(platform) != true) return@launch
                applyListResult(platform, gen, result)
                if (platformGeneration[platform] == gen) platformJobs.remove(platform)
            }
        }
    }

    private fun nextPlatformGeneration(platform: Platform): Long {
        val next = (platformGeneration[platform] ?: 0L) + 1L
        platformGeneration[platform] = next
        return next
    }

    private fun applyListResult(platform: Platform, gen: Long, result: ParcelResult<List<ExpressItem>>) {
        if (platformGeneration[platform] != gen) return
        if (sessionStore.credentials.value[platform]?.isUsableFor(platform) != true) return
        val nowMs = clock()
        when (result) {
            is ParcelResult.Success -> {
                val metadata = result.listMetadata
                _state.update { state ->
                    state.withPlatform(platform) { ps ->
                        ps.copy(
                            loading = false,
                            items = result.value,
                            loadedOnce = true,
                            updatedAt = nowMs,
                            error = null,
                            needRelogin = false,
                        )
                    }.copy(lastRefreshAt = nowMs)
                }
                if (metadata?.truncated == true) {
                    // 达到安全上限时不得把部分结果静默当成全集；保留已抓到的内容并明确告知用户。
                    publishMessage(
                        "包裹较多，本次仅同步了前 ${metadata.pagesFetched} 页，其余请到平台官方渠道查看",
                        platform,
                        null,
                    )
                }
            }
            is ParcelResult.Failure -> {
                val err = result.error
                // 失败：保留旧 items / loadedOnce / updatedAt，仅更新错误与 loading；不把一次失败当空列表。
                _state.update { state ->
                    state.withPlatform(platform) { ps ->
                        ps.copy(
                            loading = false,
                            error = err,
                            needRelogin = ps.needRelogin || err.kind == ParcelErrorKind.NEED_RELOGIN,
                        )
                    }
                }
                if (err.kind == ParcelErrorKind.RATE_LIMITED) {
                    val cooldownMs = err.retryAfterMillis ?: ParcelTimeouts.RATE_LIMIT_COOLDOWN_MS
                    beginCooldown(cooldownMs)
                    val seconds = ParcelCooldown.remainingSeconds(cooldownUntil, nowMs)
                    publishMessage("${err.message}（${seconds} 秒后可重试）", platform, err.kind)
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 详情 / 身份码 / 取件码内部实现
    // ---------------------------------------------------------------------

    private fun cancelDetailWork() {
        detailGeneration++
        detailJob?.cancel()
        detailJob = null
        detailPlatform = null
    }

    private fun finishDetailFallback(item: ExpressItem, reason: ParcelErrorKind?) {
        detailPlatform = null
        detailJob = null
        val ui = ParcelDetailUi(
            item = item,
            loading = false,
            detail = null,
            fallbackToSummary = true,
            notice = ParcelErrorPolicy.detailFallbackMessage(item.platform, reason),
        )
        _state.update { it.copy(detail = ui).reduced() }
        if (reason == ParcelErrorKind.NEED_RELOGIN) setNeedRelogin(item.platform, true)
    }

    private fun cancelIdentityWork() {
        identityGeneration++
        identityJob?.cancel()
        identityJob = null
        identityPlatform = null
    }

    private fun failIdentity(
        gen: Long,
        platform: Platform,
        kind: ParcelErrorKind,
        text: String = ParcelErrorPolicy.message(kind, platform),
    ) {
        if (gen != identityGeneration) return
        identityPlatform = null
        identityJob = null
        if (kind == ParcelErrorKind.NEED_RELOGIN) setNeedRelogin(platform, true)
        _state.update {
            it.copy(identityCode = ParcelIdentityUi(platform = platform, loading = false, error = text))
        }
        publishMessage(text, platform, kind)
    }

    private suspend fun runIdentityCountdown(
        gen: Long,
        platform: Platform,
        expireAt: Long,
    ) {
        while (true) {
            if (gen != identityGeneration) return
            val nowMs = clock()
            val remain = ParcelCountdown.remainingSeconds(expireAt, nowMs) ?: return
            if (remain <= 0) {
                var expiredNow = false
                _state.update { state ->
                    val id = state.identityCode
                    if (gen == identityGeneration && id != null && id.platform == platform &&
                        id.expireAt == expireAt && id.expired.not()
                    ) {
                        expiredNow = true
                        state.copy(
                            identityCode = id.copy(
                                code = null,
                                loading = false,
                                remainingSeconds = 0,
                                expired = true,
                                error = null,
                            ),
                        )
                    } else {
                        state
                    }
                }
                // 仅在本次倒计时确实把“当前展示的码”推进到过期时才提示；退出/换号/关闭后不再打扰。
                if (expiredNow && gen == identityGeneration) publishMessage(IDENTITY_EXPIRED_TEXT, platform, null)
                return
            }
            _state.update { state ->
                val id = state.identityCode
                if (gen == identityGeneration && id != null && id.platform == platform &&
                    id.expireAt == expireAt && id.expired.not()
                ) {
                    state.copy(identityCode = id.copy(remainingSeconds = remain))
                } else {
                    state
                }
            }
            val waitMs = ParcelCountdown.nextTickDelay(expireAt, clock()).coerceAtLeast(MIN_TICK_MS)
            delay(waitMs)
        }
    }

    private fun cancelPickupWork() {
        pickupGeneration++
        pickupJob?.cancel()
        pickupJob = null
        pickupPlatform = null
    }

    /** 只按当前状态里同平台、已登录的列表项解析缓存，不信任调用方持有的旧 item.pickupCode。 */
    private fun canonicalPickupItem(item: ExpressItem): ExpressItem? {
        val ps = _state.value.platforms[item.platform] ?: return null
        if (!ps.loggedIn) return null
        val key = ParcelMergePolicy.keyOf(item) ?: return null
        return ps.items.firstOrNull { ParcelMergePolicy.keyOf(it) == key }
    }

    private fun cachedPickupCode(item: ExpressItem): String? =
        ParcelPickupPolicy.usableCode(canonicalPickupItem(item)?.pickupCode)

    private fun finishPickup(gen: Long, item: ExpressItem, code: PickupCode?, notice: String?, kind: ParcelErrorKind?) {
        if (gen != pickupGeneration) return
        pickupPlatform = null
        pickupJob = null
        if (kind == ParcelErrorKind.NEED_RELOGIN) setNeedRelogin(item.platform, true)
        val cleanedCode = code?.let { ParcelPickupPolicy.usableCode(it.code) }
        val effectiveNotice = when {
            kind != null -> notice
            code == null -> notice ?: PICKUP_NOT_FOUND_TEXT
            cleanedCode == null -> notice ?: ParcelPickupPolicy.unavailableNotice(code.code) ?: PICKUP_NOT_FOUND_TEXT
            else -> notice
        }
        // 只有网络/限流/超时等失败才保留本次已展示的缓存码并允许重试；
        // 平台明确答复“无码/已过期/文案”时属于权威结果，必须清掉过期缓存并展示提示。
        val previous = _state.value.pickupCode
        val retainedCache = previous?.takeIf {
            kind != null && it.fromCache && it.item.platform == item.platform &&
                ParcelMergePolicy.keyOf(it.item) == ParcelMergePolicy.keyOf(item)
        }?.let { ParcelPickupPolicy.usableCode(it.code) }
        val displayCode = if (kind != null) retainedCache else cleanedCode
        _state.update {
            it.copy(
                pickupCode = ParcelPickupUi(
                    item = item,
                    loading = false,
                    code = displayCode,
                    qrContent = if (kind == null && cleanedCode != null) code?.qrContent else null,
                    fromCache = false,
                    notice = effectiveNotice,
                ),
            )
        }
        // 只让当前会话成功拿到的权威码回写列表缓存；失败时保留原值，过期/无码则清除旧缓存。
        if (kind == null) updateCachedPickupCode(item, cleanedCode)
        if (effectiveNotice != null && kind != null) publishMessage(effectiveNotice, item.platform, kind)
    }

    private fun updateCachedPickupCode(item: ExpressItem, code: String?) {
        val key = ParcelMergePolicy.keyOf(item) ?: return
        _state.update { state ->
            val ps = state.platforms[item.platform]
            if (ps == null || !ps.loggedIn || ps.items.none { ParcelMergePolicy.keyOf(it) == key }) {
                state
            } else {
                state.withPlatform(item.platform) { current ->
                    current.copy(
                        items = current.items.map { existing ->
                            if (ParcelMergePolicy.keyOf(existing) == key) existing.copy(pickupCode = code) else existing
                        },
                    )
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 平台数据清理 / 通用工具
    // ---------------------------------------------------------------------

    /** 取消并作废某平台的所有在途任务（列表刷新、详情、身份码、取件码）。 */
    private fun cancelPlatformWork(platform: Platform) {
        platformGeneration[platform] = (platformGeneration[platform] ?: 0L) + 1L
        platformJobs.remove(platform)?.cancel()
        if (detailPlatform == platform) {
            detailGeneration++
            detailJob?.cancel()
            detailJob = null
            detailPlatform = null
        }
        if (identityPlatform == platform) {
            identityGeneration++
            identityJob?.cancel()
            identityJob = null
            identityPlatform = null
        }
        if (pickupPlatform == platform) {
            pickupGeneration++
            pickupJob?.cancel()
            pickupJob = null
            pickupPlatform = null
        }
    }

    /** 立即清空某平台的全部展示数据、身份码、详情、取件码（不触碰其他平台）。 */
    private fun wipePlatform(state: ParcelUiState, platform: Platform): ParcelUiState {
        var next = state.copy(platforms = state.platforms + (platform to platformState(platform, loggedIn = false)))
        if (next.detail?.item?.platform == platform) next = next.copy(detail = null)
        if (next.identityCode?.platform == platform) next = next.copy(identityCode = null)
        if (next.pickupCode?.item?.platform == platform) next = next.copy(pickupCode = null)
        return next.reduced()
    }

    private fun ParcelUiState.withPlatform(
        platform: Platform,
        transform: (ParcelPlatformState) -> ParcelPlatformState,
    ): ParcelUiState {
        val current = platforms[platform] ?: platformState(platform)
        return copy(platforms = platforms + (platform to transform(current))).reduced()
    }

    private fun setNeedRelogin(platform: Platform, value: Boolean) {
        _state.update { state ->
            val ps = state.platforms[platform]
            if (ps == null || !ps.loggedIn || ps.needRelogin == value) state
            else state.withPlatform(platform) { it.copy(needRelogin = value) }
        }
    }

    private fun publishMessage(text: String, platform: Platform?, kind: ParcelErrorKind?) {
        val id = messageSeq.incrementAndGet()
        _state.update { it.copy(message = ParcelMessage(id = id, text = text, platform = platform, kind = kind)) }
    }

    private fun publishCooldownMessage(nowMs: Long) {
        val seconds = ParcelCooldown.remainingSeconds(cooldownUntil, nowMs)
        if (seconds <= 0) return
        val current = _state.value.message
        if (current?.kind == ParcelErrorKind.RATE_LIMITED && current.text.contains("秒后可重试") &&
            nowMs - lastCooldownMessageAt < COOLDOWN_MESSAGE_THROTTLE_MS
        ) {
            return
        }
        lastCooldownMessageAt = nowMs
        publishMessage("${ParcelErrorPolicy.message(ParcelErrorKind.RATE_LIMITED)}（${seconds} 秒后可重试）", null, ParcelErrorKind.RATE_LIMITED)
    }

    private var lastCooldownMessageAt = 0L

    private fun beginCooldown(durationMs: Long) {
        val nowMs = clock()
        cooldownUntil = maxOf(cooldownUntil, nowMs + durationMs)
        cooldownJob?.cancel()
        cooldownJob = viewModelScope.launch {
            while (isActive) {
                val now = clock()
                val remaining = cooldownUntil - now
                val seconds = ParcelCooldown.remainingSeconds(cooldownUntil, now)
                _state.update { it.copy(cooldownRemainingSeconds = seconds) }
                if (remaining <= 0L) break
                delay(min(1000L, remaining))
            }
            _state.update { it.copy(cooldownRemainingSeconds = 0) }
        }
    }

    private fun resetCooldown() {
        cooldownUntil = 0L
        cooldownJob?.cancel()
        cooldownJob = null
        _state.update { if (it.cooldownRemainingSeconds == 0) it else it.copy(cooldownRemainingSeconds = 0) }
    }

    companion object {
        const val ALIVE_CHECK_MIN_INTERVAL_MS = 60_000L
        const val AUTO_RESUME_MAX_AGE_MS = 30_000L
        private const val COOLDOWN_MESSAGE_THROTTLE_MS = 5_000L
        private const val MIN_TICK_MS = 16L
        const val IDENTITY_EXPIRED_TEXT = "身份码已过期，请重新获取"
        const val PICKUP_NOT_FOUND_TEXT = "暂未查询到取件码，请以驿站或快递柜通知为准"
    }
}
