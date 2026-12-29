package com.japt.pocket.v2.feature.navigation

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.AppCenterHudBus
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.ControlPlaneDegradedBanner
import com.japt.pocket.v2.core.designsystem.ControlPlaneGuardScreen
import com.japt.pocket.v2.core.designsystem.copyPlainText
import com.japt.pocket.v2.domain.controlplane.ControlPlaneEvaluator
import com.japt.pocket.v2.domain.controlplane.ControlPlaneFallbackAction
import com.japt.pocket.v2.domain.controlplane.ControlPlaneFallbackType
import com.japt.pocket.v2.domain.controlplane.ControlPlaneGateway
import com.japt.pocket.v2.domain.controlplane.ControlPlaneManifest
import com.japt.pocket.v2.domain.controlplane.ControlPlaneModuleIds
import com.japt.pocket.v2.domain.controlplane.ControlPlaneModuleStatus
import com.japt.pocket.v2.domain.controlplane.EffectiveModulePolicy
import com.japt.pocket.v2.domain.controlplane.ModuleWriteBlockedException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

private const val PKG_WECHAT = "com.tencent.mm"
private const val PKG_ALIPAY = "com.eg.android.AlipayGphone"

@HiltViewModel
class ControlPlaneViewModel @Inject constructor(
    private val gateway: ControlPlaneGateway,
) : ViewModel() {

    val manifest: StateFlow<ControlPlaneManifest> = gateway.manifest

    fun policyFor(moduleId: String): EffectiveModulePolicy = gateway.policyFor(moduleId)

    fun refresh(force: Boolean = false) {
        viewModelScope.launch {
            gateway.refresh(force = force)
        }
    }
}

/**
 * 后台延迟拉取控制面配置（双通道：主控 HTTPS + 静态镜像兜底），零冷启动首帧阻塞。
 */
@Composable
fun StartupControlPlaneHost(
    viewModel: ControlPlaneViewModel = hiltViewModel(),
) {
    LaunchedEffect(Unit) {
        viewModel.refresh(force = false)
    }
}

/**
 * 首页全局总控提示横幅：仅当 `manifest.globalNotice` 非空时展示，空值零占位。
 */
@Composable
fun HomeGlobalNoticeBannerSlot(
    modifier: Modifier = Modifier,
    viewModel: ControlPlaneViewModel = hiltViewModel(),
) {
    val manifest by viewModel.manifest.collectAsStateWithLifecycle()
    val notice = manifest.globalNotice.trim()
    if (notice.isEmpty()) return
    ControlPlaneDegradedBanner(
        badgeLabel = "服务提示",
        message = notice,
        modifier = modifier,
    )
}

/**
 * 单模块路由总控护栏：
 * - `FALLBACK_ONLY` / `DISABLED`（或客户端低于最低支持版本）：拦截进入原生页，展示 Apple 风格降级护栏与官方入口按钮；
 * - `DEGRADED`：顶部展示非阻塞提醒横幅，保留正常原生功能可用；
 * - `ENABLED`：直接渲染 [content]，零额外布局层级。
 */
@Composable
fun ControlPlaneRouteGate(
    moduleId: String,
    onBack: () -> Unit,
    viewModel: ControlPlaneViewModel = hiltViewModel(),
    content: @Composable () -> Unit,
) {
    val manifest by viewModel.manifest.collectAsStateWithLifecycle()
    val policy = remember(manifest, moduleId) { viewModel.policyFor(moduleId) }
    val context = LocalContext.current

    when {
        policy.isRouteBlocked -> {
            val isDisabled = policy.effectiveStatus == ControlPlaneModuleStatus.DISABLED
            val statusBadge = when {
                policy.versionBlocked -> "需更新版本"
                isDisabled -> "服务暂停"
                else -> "官方兜底"
            }
            val fallback = policy.fallbackAction
            val canLaunchFallback = !isDisabled && fallback.isAvailable
            val fallbackLabel = fallback.label.ifBlank { defaultFallbackLabel(fallback) }
            ControlPlaneGuardScreen(
                moduleTitle = policy.moduleName,
                statusBadge = statusBadge,
                isDisabled = isDisabled,
                notice = ModuleWriteBlockedException.buildBlockedMessage(policy),
                fallbackLabel = if (canLaunchFallback) fallbackLabel else null,
                onFallbackClick = if (canLaunchFallback) {
                    { launchControlPlaneFallback(context, fallback) }
                } else {
                    null
                },
                onRetryClick = {
                    viewModel.refresh(force = true)
                    AppCenterHudBus.show("正在重新同步服务状态…")
                },
                onBack = onBack,
            )
        }
        policy.isDegraded -> {
            val fallback = policy.fallbackAction
            Column(modifier = Modifier.fillMaxSize()) {
                ControlPlaneDegradedBanner(
                    badgeLabel = "${policy.moduleName} · 降级提示",
                    message = policy.notice.ifBlank { "当前第三方接口波动，如操作异常可切换官方入口" },
                    actionLabel = if (fallback.isAvailable) "官方入口" else null,
                    onActionClick = if (fallback.isAvailable) {
                        { launchControlPlaneFallback(context, fallback) }
                    } else {
                        null
                    },
                    modifier = Modifier
                        .statusBarsPadding()
                        .padding(horizontal = AppSpacing.ScreenHorizontal, vertical = 8.dp),
                )
                Box(modifier = Modifier.weight(1f)) {
                    content()
                }
            }
        }
        else -> content()
    }
}

/**
 * 快递四平台聚合路由护栏：
 * - 四大平台全部被熔断/停用时展示整页护栏；
 * - 仅部分平台降级或熔断时在页面顶部给出非阻塞提示，正常平台仍可照常刷新与取件。
 */
@Composable
fun ControlPlaneParcelRouteGate(
    onBack: () -> Unit,
    viewModel: ControlPlaneViewModel = hiltViewModel(),
    content: @Composable () -> Unit,
) {
    val manifest by viewModel.manifest.collectAsStateWithLifecycle()
    val parcelIds = remember {
        listOf(
            ControlPlaneModuleIds.PARCEL_PDD,
            ControlPlaneModuleIds.PARCEL_TAOBAO,
            ControlPlaneModuleIds.PARCEL_JD,
            ControlPlaneModuleIds.PARCEL_SF,
        )
    }
    val policies = remember(manifest) { parcelIds.map { viewModel.policyFor(it) } }
    val allBlocked = policies.all { it.isRouteBlocked }
    val affected = policies.filter { it.isRouteBlocked || it.isDegraded }

    when {
        allBlocked -> {
            val anyDisabledOnly = policies.all { it.effectiveStatus == ControlPlaneModuleStatus.DISABLED }
            val primaryNotice = policies.firstOrNull { it.notice.isNotBlank() }?.notice
                ?: "快递平台接口维护中，请暂用对应官方小程序或 App 查看取件码"
            ControlPlaneGuardScreen(
                moduleTitle = "取快递",
                statusBadge = if (anyDisabledOnly) "服务暂停" else "官方兜底",
                isDisabled = anyDisabledOnly,
                notice = primaryNotice,
                fallbackLabel = null,
                onFallbackClick = null,
                onRetryClick = {
                    viewModel.refresh(force = true)
                    AppCenterHudBus.show("正在重新同步服务状态…")
                },
                onBack = onBack,
            )
        }
        affected.isNotEmpty() -> {
            val summary = affected.joinToString("；") { p ->
                val tag = if (p.isRouteBlocked) "已暂停" else "波动"
                val detail = p.notice.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                "${p.moduleName.removePrefix("快递 · ")}$tag$detail"
            }
            Column(modifier = Modifier.fillMaxSize()) {
                ControlPlaneDegradedBanner(
                    badgeLabel = "部分快递通道状态提示",
                    message = summary,
                    modifier = Modifier
                        .statusBarsPadding()
                        .padding(horizontal = AppSpacing.ScreenHorizontal, vertical = 8.dp),
                )
                Box(modifier = Modifier.weight(1f)) {
                    content()
                }
            }
        }
        else -> content()
    }
}

private fun defaultFallbackLabel(action: ControlPlaneFallbackAction): String = when (action.type) {
    ControlPlaneFallbackType.WECHAT_MINIPROGRAM -> "打开微信「${action.target}」小程序"
    ControlPlaneFallbackType.ALIPAY_MINIPROGRAM -> "打开支付宝「${action.target}」小程序"
    ControlPlaneFallbackType.URL -> "前往官方页面"
    ControlPlaneFallbackType.NONE -> ""
}

/**
 * 统一的官方入口降级启动器：
 * - 小程序类型：复制小程序名到剪贴板 + HUD 提示 + 尝试拉起微信 / 支付宝客户端；
 * - URL 类型：校验严格 HTTPS 后直接唤起系统浏览器。
 */
internal fun launchControlPlaneFallback(
    context: Context,
    action: ControlPlaneFallbackAction,
) {
    val target = action.target.trim()
    if (target.isEmpty()) return
    when (action.type) {
        ControlPlaneFallbackType.WECHAT_MINIPROGRAM -> {
            context.copyPlainText("官方小程序", target)
            val launched = launchExternalApp(context, PKG_WECHAT)
            if (launched) {
                AppCenterHudBus.show("已复制「$target」，正在打开微信，粘贴搜索即可使用")
            } else {
                AppCenterHudBus.show("已复制「$target」，未检测到微信，请手动打开搜索")
            }
        }
        ControlPlaneFallbackType.ALIPAY_MINIPROGRAM -> {
            context.copyPlainText("官方小程序", target)
            val launched = launchExternalApp(context, PKG_ALIPAY)
            if (launched) {
                AppCenterHudBus.show("已复制「$target」，正在打开支付宝，粘贴搜索即可使用")
            } else {
                AppCenterHudBus.show("已复制「$target」，未检测到支付宝，请手动打开搜索")
            }
        }
        ControlPlaneFallbackType.URL -> {
            if (!ControlPlaneEvaluator.isValidHttpsUrl(target)) {
                AppCenterHudBus.show("官方链接格式无效")
                return
            }
            val ok = runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (!ok) AppCenterHudBus.show("无法打开浏览器，请手动访问")
        }
        ControlPlaneFallbackType.NONE -> Unit
    }
}

private fun launchExternalApp(context: Context, packageName: String): Boolean {
    return runCatching {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}
