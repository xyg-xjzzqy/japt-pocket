package com.japt.pocket.v2.feature.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.diagnostics.AppDiagnosticLog
import com.japt.pocket.v2.core.diagnostics.DiagnosticLogExport
import com.japt.pocket.v2.core.designsystem.SchemeVariant
import com.japt.pocket.v2.data.auth.AuthAccountInfo
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.domain.chat.ChatGateway
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.core.designsystem.DarkMode
import com.japt.pocket.v2.data.prefs.NavBarStyle
import com.japt.pocket.v2.data.prefs.StartTabPref
import com.japt.pocket.v2.data.prefs.HomeLayoutEditCoordinator
import com.japt.pocket.v2.core.designsystem.ThemePreset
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val busy: Boolean = false,
    val error: String? = null,
    val nickname: String = "",
    /** 对话框由 ViewModel 保留，旋转屏幕/重建 Composable 后仍能看到在途状态或失败原因。 */
    val showDialog: Boolean = false,
)

sealed interface ChatSettingsEvent {
    data object Enabled : ChatSettingsEvent
    data object Disabled : ChatSettingsEvent
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val uiPrefsStore: UiPrefsStore,
    private val authSession: AuthSessionController,
    private val cacheStore: EncryptedCacheStore,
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

    val cachedSnapshotCount: StateFlow<Int> = cacheStore.observeEntryCount().stateIn(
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
        ChatSettingsUiState(nickname = chatRepository.currentSession()?.nickname.orEmpty()),
    )
    val chatState: StateFlow<ChatSettingsUiState> = _chatState.asStateFlow()

    private val _chatEvents = MutableSharedFlow<ChatSettingsEvent>(extraBufferCapacity = 1)
    val chatEvents = _chatEvents.asSharedFlow()
    private var chatJob: Job? = null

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

    fun setAccentEnabled(enabled: Boolean) {
        viewModelScope.launch { uiPrefsStore.setAccentEnabled(enabled) }
    }

    fun openChatDialog() {
        if (_chatState.value.busy) return
        _chatState.update { it.copy(showDialog = true, error = null) }
    }

    fun dismissChatDialog() {
        if (_chatState.value.busy) return
        _chatState.update { it.copy(showDialog = false) }
    }

    /** 只在密码通过服务端校验后持久化聊天 token 并打开入口。 */
    fun enableChat(password: String, nickname: String) {
        if (_chatState.value.busy) return
        if (password.isBlank()) {
            _chatState.update { it.copy(error = "请输入聊天密码", showDialog = true) }
            return
        }
        _chatState.update { it.copy(busy = true, error = null, showDialog = true) }
        chatJob = viewModelScope.launch {
            try {
                val user = chatRepository.enable(password, nickname)
                _chatState.update {
                    it.copy(busy = false, error = null, nickname = user.nickname, showDialog = false)
                }
                _chatEvents.emit(ChatSettingsEvent.Enabled)
            } catch (ce: CancellationException) {
                _chatState.update { it.copy(busy = false) }
                throw ce
            } catch (e: Exception) {
                // 不依赖一次性事件或局部 remember：失败留在可重建的聊天 UI 状态中。
                _chatState.update {
                    it.copy(
                        busy = false,
                        error = e.message ?: "聊天开启失败，请稍后重试",
                        showDialog = true,
                    )
                }
            }
        }
    }

    /** 关闭后立即隐藏入口与清除本地会话；服务端注销短时超时不会阻塞 UI。 */
    fun disableChat() {
        if (_chatState.value.busy) return
        _chatState.update { it.copy(busy = true, error = null) }
        chatJob = viewModelScope.launch {
            try {
                chatRepository.disable()
                _chatState.update { it.copy(busy = false, error = null) }
                _chatEvents.emit(ChatSettingsEvent.Disabled)
            } catch (ce: CancellationException) {
                _chatState.update { it.copy(busy = false) }
                throw ce
            } catch (e: Exception) {
                _chatState.update { it.copy(busy = false, error = e.message ?: "关闭聊天失败，请稍后重试") }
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

    fun checkGithubUpdate() {
        // 用原子闸门而非先读 checking 再启动协程：连续点击或多线程调用只能发出一次检查。
        if (!updateCheckInFlight.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                _updateState.update { it.copy(checking = true, checkError = null) }
                val result = updateRepository.checkGithubUpdate()
                result.onSuccess { checked ->
                    val cachedApk = updateRepository.findCachedApk(checked.release)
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
}
