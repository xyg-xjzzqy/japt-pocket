package com.japt.pocket.v2.feature.me

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.CorporateButtonShape
import com.japt.pocket.v2.core.designsystem.HyperPageHeader
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.MorphIcon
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
                trailing = {
                    val settingsInteraction = remember { MutableInteractionSource() }
                    Surface(
                        onClick = onOpenSettings,
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        interactionSource = settingsInteraction,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            MorphIcon(
                                icon = AppIcons.Settings,
                                contentDescription = "应用设置",
                                tint = MaterialTheme.colorScheme.onSurface,
                                size = 20.dp,
                                interactionSource = settingsInteraction,
                            )
                        }
                    }
                },
            )

            // 清爽学籍名片（Miuix 无描边纯白大圆角卡片）
            profile?.takeIf { it.hasAcademicInfo }?.let { prof ->
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.large)
                        .clickable(onClick = onOpenAcademic),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(AppSpacing.CardPadding),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(44.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                MorphIcon(AppIcons.School, contentDescription = null, size = 22.dp, active = true)
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = listOf(prof.name, prof.studentId)
                                    .filter { it.isNotBlank() }
                                    .joinToString(" · ")
                                    .ifBlank { "在校学生" },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            val sub = listOf(prof.college, prof.major, prof.className)
                                .filter { it.isNotBlank() }
                                .joinToString(" · ")
                            if (sub.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = sub,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            calendar?.let { cal ->
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "${cal.termLabel} · 第 ${cal.currentWeek()}/${cal.totalWeeks} 周",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        MorphIcon(
                            AppIcons.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            size = 20.dp,
                        )
                    }
                }
            }

            SectionLabel("账号")

            if (account.initialized && !account.casConnected && !account.zfConnected) {
                BentoCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "登录校园账号",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "输入一次统一认证学号密码，即可同时登录门户，并用统一认证票据免密连接教务系统。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = { onOpenLogin(AuthKind.CAS) },
                        shape = CorporateButtonShape,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("去登录")
                    }
                }
            }

            // 三套校园身份统一 Miuix 无描边纯白大圆角卡片
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(AppSpacing.CardPadding), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    AccountRowItem(
                        kind = AuthKind.CAS,
                        icon = AppIcons.AccountCircle,
                        connected = account.casConnected,
                        accountHint = account.casAccountHint,
                        statusDetail = if (account.casConnected) {
                            "已登录 · ${RelativeTime.formatAge(account.casIssuedAt)}"
                        } else {
                            "用于图书馆、请假和办事大厅"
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
                            "已登录 · ${RelativeTime.formatAge(account.zfLoginAt)}"
                        } else {
                            "用于课表、成绩和空教室"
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
            title = { Text("退出${target.displayName}？") },
            text = {
                Text("退出后将清除${target.shortLabel}的登录信息与缓存，不影响本地课表。")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.signOut(target)
                        pendingSignOut = null
                        scope.launch { snackbar.showSnackbar("已退出${target.displayName}") }
                    },
                ) {
                    Text("退出登录")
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
            title = { Text("解绑完美校园？") },
            text = {
                Text("将清除校园卡登录信息与本地余额缓存，不影响宿舍电费查询。")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.signOutWanxiaoCard()
                        pendingWanxiaoSignOut = false
                        scope.launch { snackbar.showSnackbar("已解绑校园卡") }
                    },
                ) {
                    Text("解绑")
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
        status.snapshot?.totalBalance?.let { "余额 ¥${"%.2f".format(it)}" } ?: "已绑定"
    } else {
        "查看校园卡余额与消费记录"
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MorphIcon(AppIcons.CreditCard, contentDescription = null, tint = MaterialTheme.colorScheme.primary, size = 22.dp, active = status.connected)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (status.connected && maskedPhone.isNotBlank()) {
                        "校园卡 · $maskedPhone"
                    } else {
                        "完美校园"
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
                containerColor = if (status.connected) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                contentColor = if (status.connected) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                showDot = true,
                dotColor = if (status.connected) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            )
        }
        Spacer(Modifier.height(10.dp))
        if (status.connected) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpenCard, shape = CorporateButtonShape, modifier = Modifier.weight(1f)) {
                    Text("查看账单")
                }
                OutlinedButton(onClick = onSignOut, shape = CorporateButtonShape, modifier = Modifier.weight(1f)) {
                    Text("解绑")
                }
            }
        } else {
            Button(onClick = onOpenCard, shape = CorporateButtonShape, modifier = Modifier.fillMaxWidth()) {
                Text("绑定校园卡")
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
    icon: MorphGlyph,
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
            MorphIcon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, size = 22.dp, active = connected)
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
                text = if (connected) "已登录" else "未登录",
                containerColor = if (connected) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                contentColor = if (connected) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                showDot = true,
                dotColor = if (connected) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            )
        }
        Spacer(Modifier.height(10.dp))
        if (connected) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onConnect, shape = CorporateButtonShape, modifier = Modifier.weight(1f)) {
                    Text("重新登录")
                }
                OutlinedButton(onClick = onSignOut, shape = CorporateButtonShape, modifier = Modifier.weight(1f)) {
                    Text("退出登录")
                }
            }
        } else {
            Button(onClick = onConnect, shape = CorporateButtonShape, modifier = Modifier.fillMaxWidth()) {
                Text("登录${kind.shortLabel}")
            }
        }
    }
}
