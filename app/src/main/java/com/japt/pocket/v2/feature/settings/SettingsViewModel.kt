package com.japt.pocket.v2.feature.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.diagnostics.AppDiagnosticLog
import com.japt.pocket.v2.core.diagnostics.DiagnosticLogExport
import com.japt.pocket.v2.core.designsystem.SchemeVariant
import com.japt.pocket.v2.data.auth.AuthAccountInfo
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.domain.chat.ChatAccessState
import com.japt.pocket.v2.domain.chat.ChatGateway
import com.japt.pocket.v2.core.designsystem.DarkMode
import com.japt.pocket.v2.data.prefs.AppCacheRepository
import com.japt.pocket.v2.data.prefs.NavBarStyle
import com.japt.pocket.v2.data.prefs.StartTabPref
import com.japt.pocket.v2.data.prefs.SyncRefreshStrategy
import com.japt.pocket.v2.data.prefs.HomeLayoutEditCoordinator
import com.japt.pocket.v2.core.designsystem.GlassMaterialMode
import com.japt.pocket.v2.core.designsystem.ThemePreset
import com.japt.pocket.v2.core.designsystem.VisualStyle
import com.japt.pocket.v2.data.prefs.UiPrefs
import com.japt.pocket.v2.data.prefs.UiPrefsStore
import com.japt.pocket.v2.data.update.ApkDownloadState
import com.japt.pocket.v2.data.update.ApkInstallLaunchResult
import com.japt.pocket.v2.data.update.AppUpdateProtocol
import com.japt.pocket.v2.data.update.AppUpdateRepository
import com.japt.pocket.v2.data.update.CloudDriveLaunchResult
import com.japt.pocket.v2.data.update.GithubReleaseInfo
import com.japt.pocket.v2.data.update.UpdateCheckResult
import com.japt.pocket.v2.data.update.UpdateSourceConfig
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

data class UpdatePanelUiState(
    val checking: Boolean = false,
    val checkResult: UpdateCheckResult? = null,
    val checkError: String? = null,
    val downloadState: ApkDownloadState = ApkDownloadState.Idle,
)

data class ChatSettingsUiState(
    val checking: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    val studentId: String = "",
    val access: ChatAccessState = ChatAccessState(),
    val signedIn: Boolean = false,
    val notice: String? = null,
)

sealed interface ChatSettingsEvent {
    data object Entered : ChatSettingsEvent
    data object SignedOut : ChatSettingsEvent
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val uiPrefsStore: UiPrefsStore,
    private val authSession: AuthSessionController,
    private val appCacheRepository: AppCacheRepository,
    private val updateRepository: AppUpdateRepository,
    private val homeLayoutEditCoordinator: HomeLayoutEditCoordinator,
    private val chatRepository: ChatGateway,
) : ViewModel() {

    val uiPrefs: StateFlow<UiPrefs> = uiPrefsStore.flow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = UiPrefs(),
    )

    val accountInfo: StateFlow<AuthAccountInfo> = authSession.accountInfo

    val cachedSnapshotCount: StateFlow<Int> = appCacheRepository.observeCachedSnapshotCount().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = 0,
    )

    val updateConfig: UpdateSourceConfig = updateRepository.builtInConfig()

    private val _updateState = MutableStateFlow(UpdatePanelUiState())
    val updateState: StateFlow<UpdatePanelUiState> = _updateState.asStateFlow()

    private var downloadJob: Job? = null
    private var downloadGeneration = 0L
    private val updateCheckInFlight = AtomicBoolean(false)
    private val _chatState = MutableStateFlow(
        ChatSettingsUiState(
            studentId = authenticatedStudentId(accountInfo.value),
            signedIn = false,
        ),
    )
    val chatState: StateFlow<ChatSettingsUiState> = _chatState.asStateFlow()

    private val _chatEvents = MutableSharedFlow<ChatSettingsEvent>(extraBufferCapacity = 1)
    val chatEvents = _chatEvents.asSharedFlow()
    private var chatJob: Job? = null
    private var chatRequestGeneration = 0L

    init {
        viewModelScope.launch {
            var lastStudentId: String? = null
            accountInfo.collectLatest { info ->
                val studentId = authenticatedStudentId(info)
                if (lastStudentId == studentId) return@collectLatest
                val firstEmission = lastStudentId == null
                lastStudentId = studentId
                chatJob?.cancel()
                chatRequestGeneration++
                _chatState.update {
                    ChatSettingsUiState(
                        studentId = studentId,
                        signedIn = false,
                    )
                }
                if (firstEmission) {
                    // 等进入设置页的推入过渡动画落稳再读加密会话与查询聊天状态，避免首帧抢占主线程。
                    delay(SETTINGS_ENTER_DEFER_MS)
                    val hasSession = studentId.isNotBlank() && chatRepository.currentSession() != null
                    if (hasSession) {
                        _chatState.update { it.copy(signedIn = true) }
                    }
                }
                if (studentId.isNotBlank()) refreshChatStatus()
            }
        }
    }

    fun setThemePreset(preset: ThemePreset) {
        viewModelScope.launch { uiPrefsStore.setThemePreset(preset) }
    }

    fun setSchemeVariant(variant: SchemeVariant) {
        viewModelScope.launch { uiPrefsStore.setSchemeVariant(variant) }
    }

    fun setDarkMode(mode: DarkMode) {
        viewModelScope.launch { uiPrefsStore.setDarkMode(mode) }
    }

    fun setStartTab(tab: StartTabPref) {
        viewModelScope.launch { uiPrefsStore.setStartTab(tab) }
    }

    fun setNavBarStyle(style: NavBarStyle) {
        viewModelScope.launch { uiPrefsStore.setNavBarStyle(style) }
    }

    fun setVisualStyle(style: VisualStyle) {
        viewModelScope.launch { uiPrefsStore.setVisualStyle(style) }
    }

    fun setGlassMaterialMode(mode: GlassMaterialMode) {
        viewModelScope.launch { uiPrefsStore.setGlassMaterialMode(mode) }
    }

    fun setReduceTransparency(enabled: Boolean) {
        viewModelScope.launch { uiPrefsStore.setReduceTransparency(enabled) }
    }

    fun setAccentEnabled(enabled: Boolean) {
        viewModelScope.launch { uiPrefsStore.setAccentEnabled(enabled) }
    }

    fun setSyncRefreshStrategy(strategy: SyncRefreshStrategy) {
        viewModelScope.launch { uiPrefsStore.setSyncRefreshStrategy(strategy) }
    }

    fun setBackgroundSyncEnabled(enabled: Boolean) {
        viewModelScope.launch { uiPrefsStore.setBackgroundSyncEnabled(enabled) }
    }

    /** 申请、审批、黑名单和设备绑定是否可进入均由服务端判定；客户端只展示结果。 */
    fun refreshChatStatus() {
        val current = _chatState.value
        if (current.busy || current.checking) return
        val studentId = current.studentId.trim()
        val validation = chatStudentIdError(studentId)
        if (validation != null) {
            _chatState.update { it.copy(checking = false, error = validation) }
            return
        }
        val generation = ++chatRequestGeneration
        _chatState.update { it.copy(checking = true, error = null) }
        chatJob = viewModelScope.launch {
            try {
                val access = chatRepository.accessStatus(studentId)
                if (generation != chatRequestGeneration) return@launch
                _chatState.update {
                    it.copy(
                        checking = false,
                        error = null,
                        studentId = studentId,
                        access = access,
                        signedIn = chatRepository.currentSession() != null,
                    )
                }
            } catch (ce: CancellationException) {
                if (generation == chatRequestGeneration) _chatState.update { it.copy(checking = false) }
                throw ce
            } catch (e: Exception) {
                if (generation != chatRequestGeneration) return@launch
                _chatState.update {
                    it.copy(checking = false, error = e.message ?: "查询聊天开通状态失败，请稍后重试")
                }
            }
        }
    }

    fun applyChat() {
        val current = _chatState.value
        if (current.busy) return
        val studentId = current.studentId.trim()
        val validation = chatStudentIdError(studentId)
        if (validation != null) {
            _chatState.update { it.copy(error = validation) }
            return
        }
        val generation = ++chatRequestGeneration
        _chatState.update { it.copy(busy = true, error = null) }
        chatJob = viewModelScope.launch {
            try {
                val access = chatRepository.applyAccess(studentId)
                if (generation != chatRequestGeneration) return@launch
                _chatState.update {
                    it.copy(
                        busy = false,
                        error = null,
                        studentId = studentId,
                        access = access,
                        signedIn = chatRepository.currentSession() != null,
                    )
                }
            } catch (ce: CancellationException) {
                if (generation == chatRequestGeneration) _chatState.update { it.copy(busy = false) }
                throw ce
            } catch (e: Exception) {
                if (generation != chatRequestGeneration) return@launch
                _chatState.update { it.copy(busy = false, error = e.message ?: "提交申请失败，请稍后重试") }
            }
        }
    }

    /** 点击进入时才向服务端换取会话，未审批、黑名单或设备不匹配都不会拿到 token。 */
    fun enterChat() {
        val current = _chatState.value
        if (current.busy) return
        val studentId = current.studentId.trim()
        val validation = chatStudentIdError(studentId)
        if (validation != null) {
            _chatState.update { it.copy(error = validation) }
            return
        }
        val generation = ++chatRequestGeneration
        _chatState.update { it.copy(busy = true, error = null) }
        chatJob = viewModelScope.launch {
            try {
                chatRepository.enterAccess(studentId)
                if (generation != chatRequestGeneration) return@launch
                _chatState.update { it.copy(busy = false, error = null, signedIn = true) }
                _chatEvents.emit(ChatSettingsEvent.Entered)
            } catch (ce: CancellationException) {
                if (generation == chatRequestGeneration) _chatState.update { it.copy(busy = false) }
                throw ce
            } catch (e: Exception) {
                if (generation != chatRequestGeneration) return@launch
                _chatState.update { it.copy(busy = false, error = e.message ?: "进入聊天失败，请稍后重试") }
            }
        }
    }

    /** 仅清除本机会话；审批资格保留，下次进入仍由服务端校验审批和黑名单。 */
    fun leaveChat() {
        if (_chatState.value.busy) return
        val generation = ++chatRequestGeneration
        _chatState.update { it.copy(busy = true, error = null) }
        chatJob = viewModelScope.launch {
            try {
                chatRepository.disable()
                if (generation != chatRequestGeneration) return@launch
                _chatState.update { it.copy(busy = false, error = null, signedIn = false) }
                _chatEvents.emit(ChatSettingsEvent.SignedOut)
            } catch (ce: CancellationException) {
                if (generation == chatRequestGeneration) _chatState.update { it.copy(busy = false) }
                throw ce
            } catch (e: Exception) {
                if (generation != chatRequestGeneration) return@launch
                _chatState.update { it.copy(busy = false, error = e.message ?: "退出聊天失败，请稍后重试") }
            }
        }
    }

    /** 二次确认后永久删除聊天账号；黑名单与审核记录由服务端保留。 */
    fun deleteChatAccount() {
        val current = _chatState.value
        if (current.busy) return
        val studentId = authenticatedStudentId(accountInfo.value)
        if (studentId.isBlank()) {
            _chatState.update { it.copy(error = "请先登录统一身份认证后再管理聊天账号") }
            return
        }
        val generation = ++chatRequestGeneration
        _chatState.update { it.copy(busy = true, error = null, notice = null) }
        chatJob = viewModelScope.launch {
            try {
                chatRepository.deleteAccount(studentId)
                if (generation != chatRequestGeneration) return@launch
                _chatState.update {
                    it.copy(
                        busy = false,
                        error = null,
                        signedIn = false,
                        access = ChatAccessState(),
                        notice = "聊天账号已删除，本机聊天会话已退出",
                    )
                }
                _chatEvents.emit(ChatSettingsEvent.SignedOut)
            } catch (ce: CancellationException) {
                if (generation == chatRequestGeneration) _chatState.update { it.copy(busy = false) }
                throw ce
            } catch (e: Exception) {
                if (generation != chatRequestGeneration) return@launch
                _chatState.update { it.copy(busy = false, error = e.message ?: "删除聊天账号失败，请稍后重试") }
            }
        }
    }

    fun clearChatError() {
        if (_chatState.value.error != null) _chatState.update { it.copy(error = null) }
    }

    fun startHomeLayoutEditing() {
        homeLayoutEditCoordinator.begin()
    }

    fun setAutoReloginEnabled(enabled: Boolean) {
        authSession.setAutoReloginEnabled(enabled)
    }

    fun clearAllCache() {
        cancelApkDownload()
        viewModelScope.launch {
            authSession.clearAllEncryptedCache()
            updateRepository.clearDownloadedApks()
        }
    }

    internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    fun checkGithubUpdate() {
        // 用原子闸门而非先读 checking 再启动协程：连续点击或多线程调用只能发出一次检查。
        if (!updateCheckInFlight.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                _updateState.update { it.copy(checking = true, checkError = null) }
                val result = updateRepository.checkGithubUpdate()
                result.onSuccess { checked ->
                    val cachedApk = withContext(ioDispatcher) {
                        updateRepository.findCachedApk(checked.release)
                    }
                    _updateState.update { current ->
                        val nextDownload = when {
                            current.downloadState is ApkDownloadState.Downloading -> current.downloadState
                            cachedApk != null -> ApkDownloadState.Ready(
                                filePath = cachedApk.absolutePath,
                                fileName = cachedApk.name,
                                sizeBytes = cachedApk.length(),
                            )
                            else -> ApkDownloadState.Idle
                        }
                        current.copy(
                            checking = false,
                            checkResult = checked,
                            checkError = null,
                            downloadState = nextDownload,
                        )
                    }
                }.onFailure { err ->
                    _updateState.update {
                        it.copy(
                            checking = false,
                            checkError = err.message ?: "检查更新失败，请检查网络或改用网盘更新",
                        )
                    }
                }
            } finally {
                // 取消或非预期异常也必须释放闸门，避免页面永久卡在 checking。
                _updateState.update { it.copy(checking = false) }
                updateCheckInFlight.set(false)
            }
        }
    }

    fun startApkDownload(release: GithubReleaseInfo) {
        downloadJob?.cancel()
        val generation = ++downloadGeneration
        val displayName = AppUpdateProtocol.sanitizeApkFileName(release.apkName, release.tagName)
        downloadJob = viewModelScope.launch {
            _updateState.update {
                it.copy(
                    downloadState = ApkDownloadState.Downloading(
                        fileName = displayName,
                        downloadedBytes = 0L,
                        totalBytes = release.apkSizeBytes,
                    ),
                )
            }
            try {
                val downloaded = updateRepository.downloadApk(
                    release = release,
                    onProgress = { done, total ->
                        _updateState.update { state ->
                            if (generation != downloadGeneration) state
                            else state.copy(
                                    downloadState = ApkDownloadState.Downloading(
                                        fileName = displayName,
                                        downloadedBytes = done,
                                        totalBytes = total,
                                    ),
                                )
                        }
                    },
                )
                downloaded.onSuccess { file ->
                    _updateState.update {
                        if (generation != downloadGeneration) it
                        else it.copy(
                                downloadState = ApkDownloadState.Ready(
                                    filePath = file.absolutePath,
                                    fileName = file.name,
                                    sizeBytes = file.length(),
                                ),
                            )
                    }
                }.onFailure { err ->
                    _updateState.update {
                        if (generation != downloadGeneration) it
                        else it.copy(
                                downloadState = ApkDownloadState.Failed(
                                    err.message ?: "下载安装包失败，请重试或改用网盘下载",
                                ),
                            )
                    }
                }
            } catch (ce: CancellationException) {
                _updateState.update {
                    if (generation == downloadGeneration) it.copy(downloadState = ApkDownloadState.Idle) else it
                }
                throw ce
            }
        }
    }

    fun cancelApkDownload() {
        downloadGeneration++
        downloadJob?.cancel()
        downloadJob = null
        _updateState.update { it.copy(downloadState = ApkDownloadState.Idle) }
    }

    fun installDownloadedApk(context: Context, filePath: String): ApkInstallLaunchResult =
        updateRepository.installApk(context, File(filePath))

    fun openUnknownSourcesSettings(context: Context): Boolean =
        updateRepository.openUnknownSourcesSettings(context)

    fun openExternalUrl(context: Context, url: String): Boolean =
        updateRepository.openExternalUrl(context, url)

    fun openCloudDrive(context: Context): CloudDriveLaunchResult =
        updateRepository.openCloudDrive(context)

    fun createLogExport(): DiagnosticLogExport = AppDiagnosticLog.createExport()

    companion object {
        const val MAX_CHAT_STUDENT_ID_LENGTH = 32
        private const val SETTINGS_ENTER_DEFER_MS = 260L
    }
}

private fun chatStudentIdError(studentId: String): String? = when {
    studentId.isBlank() -> "请先登录统一身份认证"
    studentId.length > SettingsViewModel.MAX_CHAT_STUDENT_ID_LENGTH -> "学号格式不正确"
    studentId.any { it.isWhitespace() || it.isISOControl() } -> "学号格式不正确"
    else -> null
}

/** 聊天申请的学号只取统一身份认证的登录账号，绝不回退到教务账号或用户输入。 */
private fun authenticatedStudentId(info: AuthAccountInfo): String =
    info.casAccountHint?.trim().orEmpty()
