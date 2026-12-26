package com.japt.pocket.v2.feature.settings

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.BuildConfig
import com.japt.pocket.v2.core.designsystem.AppCenterHudBus
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.kyant.capsule.ContinuousRoundedRectangle
import com.japt.pocket.v2.data.update.ApkDownloadState
import com.japt.pocket.v2.data.update.ApkInstallLaunchResult
import com.japt.pocket.v2.data.update.AppUpdateProtocol
import com.japt.pocket.v2.data.update.AppUpdateRepository
import com.japt.pocket.v2.data.update.CloudDriveLaunchResult
import com.japt.pocket.v2.data.update.GithubReleaseInfo
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

data class StartupUpdateUiState(
    val visible: Boolean = false,
    val release: GithubReleaseInfo? = null,
    val downloadState: ApkDownloadState = ApkDownloadState.Idle,
)

@HiltViewModel
class StartupUpdateViewModel @Inject constructor(
    private val updateRepository: AppUpdateRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(StartupUpdateUiState())
    val state: StateFlow<StartupUpdateUiState> = _state.asStateFlow()

    val cloudDriveName: String = updateRepository.builtInConfig().cloudDriveName
    val cloudDriveCode: String = updateRepository.builtInConfig().cloudDriveCode

    private var downloadJob: Job? = null
    private var downloadGeneration = 0L

    fun checkOnLaunchIfNeeded() {
        viewModelScope.launch {
            // 错开冷启动首帧渲染，静默检查不打扰正常使用
            delay(650L)
            // 延迟期间退出/取消不占用启动检查机会；并发调用仍由仓库的原子占位保证只检查一次。
            if (!updateRepository.consumeLaunchCheckSlot()) return@launch
            updateRepository.checkGithubUpdate().onSuccess { checked ->
                if (!checked.hasNewVersion) return@onSuccess
                val cachedApk = withContext(Dispatchers.IO) {
                    updateRepository.findCachedApk(checked.release)
                }
                _state.value = StartupUpdateUiState(
                    visible = true,
                    release = checked.release,
                    downloadState = if (cachedApk != null) {
                        ApkDownloadState.Ready(
                            filePath = cachedApk.absolutePath,
                            fileName = cachedApk.name,
                            sizeBytes = cachedApk.length(),
                        )
                    } else {
                        ApkDownloadState.Idle
                    },
                )
            }
        }
    }

    fun startGithubDownload() {
        val release = _state.value.release ?: return
        downloadJob?.cancel()
        val generation = ++downloadGeneration
        val displayName = AppUpdateProtocol.sanitizeApkFileName(release.apkName, release.tagName)
        downloadJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    downloadState = ApkDownloadState.Downloading(
                        fileName = displayName,
                        downloadedBytes = 0L,
                        totalBytes = release.apkSizeBytes,
                    ),
                )
            }
            try {
                val result = updateRepository.downloadApk(
                    release = release,
                    onProgress = { done, total ->
                        _state.update { s ->
                            if (generation != downloadGeneration) s
                            else s.copy(
                                    downloadState = ApkDownloadState.Downloading(
                                        fileName = displayName,
                                        downloadedBytes = done,
                                        totalBytes = total,
                                    ),
                                )
                        }
                    },
                )
                result.onSuccess { file ->
                    _state.update {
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
                    _state.update {
                        if (generation != downloadGeneration) it
                        else it.copy(
                                downloadState = ApkDownloadState.Failed(
                                    err.message ?: "下载失败，请重试或改用网盘更新",
                                ),
                            )
                    }
                }
            } catch (ce: CancellationException) {
                _state.update {
                    if (generation == downloadGeneration) it.copy(downloadState = ApkDownloadState.Idle) else it
                }
                throw ce
            }
        }
    }

    fun cancelDownload() {
        downloadGeneration++
        downloadJob?.cancel()
        downloadJob = null
        _state.update { it.copy(downloadState = ApkDownloadState.Idle) }
    }

    fun dismiss() {
        downloadGeneration++
        downloadJob?.cancel()
        downloadJob = null
        _state.update { it.copy(visible = false, downloadState = ApkDownloadState.Idle) }
    }

    fun installApk(context: Context, filePath: String): ApkInstallLaunchResult =
        updateRepository.installApk(context, File(filePath))

    fun openUnknownSourcesSettings(context: Context): Boolean =
        updateRepository.openUnknownSourcesSettings(context)

    fun openCloudDrive(context: Context): CloudDriveLaunchResult =
        updateRepository.openCloudDrive(context)

    fun openExternalUrl(context: Context, url: String): Boolean =
        updateRepository.openExternalUrl(context, url)
}

/**
 * 全局冷启动更新检测弹窗宿主：挂载于根导航容器内，发现新版本时自动提示。
 */
@Composable
fun StartupUpdateHost(
    viewModel: StartupUpdateViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    var showPermissionDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.checkOnLaunchIfNeeded()
    }

    val release = state.release
    if (state.visible && release != null) {
        AlertDialog(
            shape = ContinuousRoundedRectangle(32.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            tonalElevation = 0.dp,
            onDismissRequest = {
                if (state.downloadState !is ApkDownloadState.Downloading) {
                    viewModel.dismiss()
                }
            },
            icon = {
                MorphIcon(
                    icon = AppIcons.SystemUpdate,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    active = true,
                    drawOnEnter = true,
                )
            },
            title = {
                Text("发现新版本 v${release.versionName}", fontWeight = FontWeight.Bold)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StatusPill(
                            text = "v${BuildConfig.VERSION_NAME} → v${release.versionName}",
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        if (release.apkSizeBytes > 0L) {
                            Text(
                                text = AppUpdateProtocol.formatByteSize(release.apkSizeBytes),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    if (release.body.isNotBlank()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 180.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            Text(
                                text = release.body,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    when (val dl = state.downloadState) {
                        ApkDownloadState.Idle -> Unit

                        is ApkDownloadState.Downloading -> {
                            val pct = dl.progress
                            if (pct != null) {
                                LinearProgressIndicator(
                                    progress = { pct },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                            val done = AppUpdateProtocol.formatByteSize(dl.downloadedBytes)
                            val total = if (dl.totalBytes > 0L) " / ${AppUpdateProtocol.formatByteSize(dl.totalBytes)}" else ""
                            val pctText = pct?.let { " · ${(it * 100).toInt()}%" }.orEmpty()
                            Text(
                                text = "正在下载 $done$total$pctText",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        is ApkDownloadState.Ready -> {
                            Text(
                                text = "新版本安装包已就绪，点击下方按钮即可安装。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        is ApkDownloadState.Failed -> {
                            Text(
                                text = dl.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }

                    Spacer(Modifier.height(2.dp))

                    when (val dl = state.downloadState) {
                        is ApkDownloadState.Downloading -> {
                            FilledTonalButton(
                                onClick = { viewModel.cancelDownload() },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("取消下载")
                            }
                        }

                        is ApkDownloadState.Ready -> {
                            Button(
                                onClick = {
                                    when (val res = viewModel.installApk(context, dl.filePath)) {
                                        ApkInstallLaunchResult.Launched -> Unit
                                        ApkInstallLaunchResult.PermissionRequired -> showPermissionDialog = true
                                        is ApkInstallLaunchResult.Failed -> {
                                            AppCenterHudBus.show(res.message)
                                        }
                                    }
                                },
                                shape = CircleShape,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("立即安装更新")
                            }
                        }

                        else -> {
                            Button(
                                onClick = {
                                    if (release.hasApkAsset) {
                                        viewModel.startGithubDownload()
                                    } else if (release.htmlUrl.isNotBlank()) {
                                        viewModel.openExternalUrl(context, release.htmlUrl)
                                    }
                                },
                                shape = CircleShape,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                MorphIcon(AppIcons.CloudDownload, contentDescription = null, size = 17.dp)
                                Spacer(Modifier.width(6.dp))
                                Text("GitHub 更新")
                            }
                        }
                    }

                    FilledTonalButton(
                        onClick = {
                            when (val res = viewModel.openCloudDrive(context)) {
                                is CloudDriveLaunchResult.Opened -> {
                                    val hint = if (res.copiedCode != null) {
                                        "已复制密码 ${res.copiedCode}，正在打开${viewModel.cloudDriveName}"
                                    } else {
                                        "正在打开${viewModel.cloudDriveName}"
                                    }
                                    AppCenterHudBus.show(hint)
                                }
                                CloudDriveLaunchResult.NotConfigured -> {
                                    AppCenterHudBus.show("网盘更新链接暂未配置")
                                }
                                is CloudDriveLaunchResult.Failed -> {
                                    AppCenterHudBus.show(res.message)
                                }
                            }
                        },
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        MorphIcon(AppIcons.Cloud, contentDescription = null, size = 17.dp)
                        Spacer(Modifier.width(6.dp))
                        val suffix = viewModel.cloudDriveCode.trim().takeIf { it.isNotBlank() }?.let { "（密码 $it）" }.orEmpty()
                        Text("网盘更新$suffix")
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { viewModel.dismiss() }) {
                    Text("暂不更新")
                }
            },
        )
    }

    if (showPermissionDialog) {
        InstallPermissionDialog(
            onDismiss = { showPermissionDialog = false },
            onOpenSettings = {
                showPermissionDialog = false
                if (!viewModel.openUnknownSourcesSettings(context)) {
                    AppCenterHudBus.show("无法打开系统授权页")
                }
            },
        )
    }
}
