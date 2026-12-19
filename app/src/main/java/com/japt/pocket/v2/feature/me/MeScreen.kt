package com.japt.pocket.v2.feature.me

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.HyperPageHeader
import com.japt.pocket.v2.core.designsystem.RelativeTime
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.domain.auth.AuthKind
import kotlinx.coroutines.launch

@Composable
fun MeScreen(
    onOpenLogin: (AuthKind) -> Unit,
    onOpenAcademic: () -> Unit = {},
    onOpenCampusCard: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    scrollToTopTick: Int = 0,
    viewModel: MeViewModel = hiltViewModel(),
) {
    val account by viewModel.accountInfo.collectAsStateWithLifecycle()
    val wanxiaoCard by viewModel.wanxiaoCardStatus.collectAsStateWithLifecycle()
    val profile by viewModel.studentProfile.collectAsStateWithLifecycle()
    val calendar by viewModel.officialCalendar.collectAsStateWithLifecycle()
    val scrollState = rememberScrollState()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var pendingSignOut by remember { mutableStateOf<AuthKind?>(null) }
    var pendingWanxiaoSignOut by remember { mutableStateOf(false) }

    LaunchedEffect(scrollToTopTick) {
        if (scrollToTopTick > 0) scrollState.animateScrollTo(0)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(bottom = padding.calculateBottomPadding())
                .verticalScroll(scrollState)
                .padding(
                    start = AppSpacing.ScreenHorizontal,
                    end = AppSpacing.ScreenHorizontal,
                    top = AppSpacing.PageTop,
                    bottom = AppSpacing.PageBottom,
                ),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionGap),
        ) {
            HyperPageHeader(
                title = "我的",
                subtitle = "学籍名片与校园账号连接",
                trailing = {
                    IconButton(onClick = onOpenSettings) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerLow),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Settings,
                                contentDescription = "应用设置",
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(21.dp),
                            )
                        }
                    }
                },
            )

            // 学籍名片
            profile?.takeIf { it.hasAcademicInfo }?.let { prof ->
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.large)
                        .clickable(onClick = onOpenAcademic),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(AppIcons.School, contentDescription = null, modifier = Modifier.size(26.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = listOf(prof.name, prof.studentId)
                                    .filter { it.isNotBlank() }
                                    .joinToString(" · ")
                                    .ifBlank { "在校学生" },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            val sub = listOf(prof.college, prof.major, prof.className)
                                .filter { it.isNotBlank() }
                                .joinToString(" · ")
                            if (sub.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = sub,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.82f),
                                )
                            }
                            calendar?.let { cal ->
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = "${cal.termLabel} · 第 ${cal.currentWeek()}/${cal.totalWeeks} 周",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f),
                                )
                            }
                        }
                        Icon(AppIcons.ChevronRight, contentDescription = null)
                    }
                }
            }

            SectionLabel("校园账号连接")

            if (account.initialized && !account.casConnected && !account.zfConnected) {
                BentoCard(
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Text(
                        "一次账密一键双登",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "只需输入一次学号密码，即可同时连接智慧门户与正方教务，并支持在设置中管理本地硬件加密无感续签。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = { onOpenLogin(AuthKind.CAS) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("一键连接校园账号")
                    }
                }
            }

            // 三套校园身份合并在澎湃 OS 无描边纯白分组卡片内
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    AccountRowItem(
                        kind = AuthKind.CAS,
                        icon = Icons.Rounded.AccountCircle,
                        connected = account.casConnected,
                        accountHint = account.casAccountHint,
                        statusDetail = if (account.casConnected) {
                            "已连接 · 末次活跃 ${RelativeTime.formatAge(account.casIssuedAt)}"
                        } else {
                            "同步图书馆、学生请假、办事大厅与校园速览"
                        },
                        onConnect = { onOpenLogin(AuthKind.CAS) },
                        onSignOut = { pendingSignOut = AuthKind.CAS },
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                    AccountRowItem(
                        kind = AuthKind.ZF,
                        icon = AppIcons.School,
                        connected = account.zfConnected,
                        accountHint = account.zfAccountHint,
                        statusDetail = if (account.zfConnected) {
                            "会话活跃 · 末次登录 ${RelativeTime.formatAge(account.zfLoginAt)}"
                        } else {
                            "同步课表、成绩、空教室、选课与官方校历"
                        },
                        onConnect = { onOpenLogin(AuthKind.ZF) },
                        onSignOut = { pendingSignOut = AuthKind.ZF },
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                    WanxiaoAccountRowItem(
                        status = wanxiaoCard,
                        onOpenCard = onOpenCampusCard,
                        onSignOut = { pendingWanxiaoSignOut = true },
                    )
                }
            }

            Spacer(Modifier.height(4.dp))
        }
    }

    pendingSignOut?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingSignOut = null },
            title = { Text("断开${target.displayName}？") },
            text = {
                Text("将清除本地保存的${target.shortLabel}登录状态、加密密码与对应缓存（不影响另一套校园身份与本地课表）。")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.signOut(target)
                        pendingSignOut = null
                        scope.launch { snackbar.showSnackbar("已断开${target.displayName}并清空对应缓存") }
                    },
                ) {
                    Text("确认断开")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingSignOut = null }) {
                    Text("取消")
                }
            },
        )
    }

    if (pendingWanxiaoSignOut) {
        AlertDialog(
            onDismissRequest = { pendingWanxiaoSignOut = false },
            title = { Text("解绑完美校园账号？") },
            text = {
                Text("将清除本地保存的完美校园登录态、加密密码与校园卡缓存（不影响宿舍电费免登录查询与校园统一认证）。")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.signOutWanxiaoCard()
                        pendingWanxiaoSignOut = false
                        scope.launch { snackbar.showSnackbar("已解绑完美校园校园卡账号") }
                    },
                ) {
                    Text("确认解绑")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingWanxiaoSignOut = false }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun WanxiaoAccountRowItem(
    status: MeWanxiaoCardStatus,
    onOpenCard: () -> Unit,
    onSignOut: () -> Unit,
) {
    val maskedPhone = status.snapshot?.phoneMasked?.takeIf { it.isNotBlank() }
        ?: status.phoneHint.takeIf { it.length == 11 }?.let { "${it.take(3)}****${it.takeLast(4)}" }.orEmpty()
    val detail = if (status.connected) {
        buildList {
            status.snapshot?.totalBalance?.let { add("实时余额 ¥${"%.2f".format(it)}") }
            add(if (status.snapshot?.autoRenewEnabled == true) "密码加密托管 · 无感续期" else "短信令牌保活")
        }.joinToString(" · ")
    } else {
        "绑定后首页与一卡通页实时同步完美校园校园卡余额与流水"
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(AppIcons.CreditCard, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (status.connected && maskedPhone.isNotBlank()) {
                        "完美校园校园卡 · $maskedPhone"
                    } else {
                        "完美校园校园卡"
                    },
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusPill(
                text = if (status.connected) "已绑定" else "未绑定",
                containerColor = if (status.connected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                contentColor = if (status.connected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(10.dp))
        if (status.connected) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpenCard, modifier = Modifier.weight(1f)) {
                    Text("管理 / 查看账单")
                }
                OutlinedButton(onClick = onSignOut, modifier = Modifier.weight(1f)) {
                    Text("解绑并清缓存")
                }
            }
        } else {
            Button(onClick = onOpenCard, modifier = Modifier.fillMaxWidth()) {
                Text("绑定完美校园校园卡")
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

@Composable
private fun AccountRowItem(
    kind: AuthKind,
    icon: ImageVector,
    connected: Boolean,
    accountHint: String?,
    statusDetail: String,
    onConnect: () -> Unit,
    onSignOut: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (connected && !accountHint.isNullOrBlank()) {
                        "${kind.displayName} · $accountHint"
                    } else {
                        kind.displayName
                    },
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = statusDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusPill(
                text = if (connected) "已连接" else "未连接",
                containerColor = if (connected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                contentColor = if (connected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(10.dp))
        if (connected) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onConnect, modifier = Modifier.weight(1f)) {
                    Text("重新连接")
                }
                OutlinedButton(onClick = onSignOut, modifier = Modifier.weight(1f)) {
                    Text("断开并清缓存")
                }
            }
        } else {
            Button(onClick = onConnect, modifier = Modifier.fillMaxWidth()) {
                Text("连接${kind.shortLabel}")
            }
        }
    }
}
