package com.japt.pocket.v2.feature.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.SchemeVariant
import com.japt.pocket.v2.data.auth.AuthAccountInfo
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.prefs.DarkMode
import com.japt.pocket.v2.data.prefs.StartTabPref
import com.japt.pocket.v2.data.prefs.ThemePreset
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
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

data class UpdatePanelUiState(
    val checking: Boolean = false,
    val checkResult: UpdateCheckResult? = null,
    val checkError: String? = null,
    val downloadState: ApkDownloadState = ApkDownloadState.Idle,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val uiPrefsStore: UiPrefsStore,
    private val authSession: AuthSessionController,
    private val cacheStore: EncryptedCacheStore,
    private val updateRepository: AppUpdateRepository,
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
        if (_updateState.value.checking) return
        viewModelScope.launch {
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
}
