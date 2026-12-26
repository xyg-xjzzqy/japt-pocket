package com.japt.pocket.v2.feature.me

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import com.japt.pocket.v2.core.designsystem.AppRadii
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.CorporateButtonShape
import com.japt.pocket.v2.core.designsystem.ExpressiveSectionHeader
import com.japt.pocket.v2.core.designsystem.IconMicroBadge
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.designsystem.RelativeTime
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.hyperSpringPress
import com.japt.pocket.v2.core.designsystem.rememberMinuteNowMillis
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.core.navigation.LocalBottomBarOverlayPadding
import com.japt.pocket.v2.data.auth.AuthAccountInfo
import com.japt.pocket.v2.data.me.ME_DEFAULT_SIGNATURE
import com.japt.pocket.v2.data.zf.ZfCalendarInfo
import com.japt.pocket.v2.data.zf.ZfStudentProfile
import com.japt.pocket.v2.domain.auth.AuthKind
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private val ProfileCardShape = RoundedCornerShape(AppRadii.Modal)
private val ServiceTileShape = RoundedCornerShape(AppRadii.Artwork)
private val SoftPanelShape = RoundedCornerShape(AppRadii.Container)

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
    val customization by viewModel.profileCustomization.collectAsStateWithLifecycle()
    val editorState by viewModel.editorState.collectAsStateWithLifecycle()
    val avatarPhoto = rememberMeProfileImage(customization.avatarPath)
    val coverPhoto = rememberMeProfileImage(customization.coverPath)
    val scrollState = rememberScrollState()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val reduceMotion = rememberReduceMotion()
    val density = LocalDensity.current
    val maxCoverPullPx = with(density) { MeCoverMaxPull.toPx() }
    val coverPullPx = remember { mutableFloatStateOf(0f) }
    val coverSettleJob = remember { mutableStateOf<Job?>(null) }
    val coverPullConnection = remember(scrollState, maxCoverPullPx, reduceMotion) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (source != NestedScrollSource.UserInput || available.y <= 0f || scrollState.value != 0) {
                    return Offset.Zero
                }
                val current = coverPullPx.floatValue
                val next = nextMeCoverPull(current, available.y, maxCoverPullPx)
                if (next <= current) return Offset.Zero
                coverSettleJob.value?.cancel()
                coverSettleJob.value = null
                coverPullPx.floatValue = next
                // 已转成封面展开幅度的下拉全部由个人页消费，避免同时触发系统 Overscroll 拉伸。
                return Offset(0f, available.y)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (coverPullPx.floatValue <= 0f) return Velocity.Zero
                coverSettleJob.value?.cancel()
                coverSettleJob.value = scope.launch {
                    animate(
                        initialValue = coverPullPx.floatValue,
                        targetValue = 0f,
                        animationSpec = if (reduceMotion) snap() else AppMotion.settleSpec(),
                    ) { value, _ ->
                        coverPullPx.floatValue = value
                    }
                    coverPullPx.floatValue = 0f
                }
                return Velocity.Zero
            }
        }
    }
    val coverPullExtra = with(density) { coverPullPx.floatValue.toDp() }
    var pendingSignOut by remember { mutableStateOf<AuthKind?>(null) }
    var pendingWanxiaoSignOut by remember { mutableStateOf(false) }
    var showProfileEditor by rememberSaveable { mutableStateOf(false) }
    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.updateAvatar(uri)
    }
    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.updateCover(uri)
    }
    // 有已登录账号才启动分钟时钟；仅在页面可见时收集，离开页面或进入后台自动取消。
    val accountNowMillis = if (account.casConnected || account.zfConnected) {
        rememberMinuteNowMillis()
    } else {
        0L
    }

    LaunchedEffect(scrollToTopTick) {
        if (scrollToTopTick > 0) scrollState.animateScrollTo(0)
    }

    val academicProfile = profile?.takeIf { it.hasAcademicInfo }
    val displayName = profile?.name?.trim().takeUnless { it.isNullOrBlank() } ?: "校园同学"
    val avatarInitial = remember(displayName) { avatarInitialOf(displayName) }
    val identityLine = when {
        !profile?.studentId.isNullOrBlank() -> "学号 ${profile?.studentId?.trim().orEmpty()}"
        !profile?.college.isNullOrBlank() -> profile?.college?.trim().orEmpty()
        account.casConnected || account.zfConnected -> listOfNotNull(
            account.zfAccountHint?.takeIf { it.isNotBlank() },
            account.casAccountHint?.takeIf { it.isNotBlank() },
        ).firstOrNull() ?: "校园账号已连接"
        account.initialized -> "登录后同步学籍与校园服务"
        else -> "正在整理你的校园主页"
    }
    val connectedCount = listOf(
        account.casConnected,
        account.zfConnected,
        wanxiaoCard.connected,
    ).count { it }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = padding.calculateBottomPadding())
                .nestedScroll(coverPullConnection)
                .clipToBounds(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState),
            ) {
                MeProfileHero(
                    displayName = displayName,
                    avatarInitial = avatarInitial,
                    avatarPhoto = avatarPhoto,
                    coverPhoto = coverPhoto,
                    identityLine = identityLine,
                    extraHeight = coverPullExtra,
                    onEditProfile = {
                        viewModel.clearEditorFeedback()
                        showProfileEditor = true
                    },
                    onOpenSettings = onOpenSettings,
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = AppSpacing.ScreenHorizontal,
                            end = AppSpacing.ScreenHorizontal,
                            top = 4.dp,
                            bottom = AppSpacing.PageBottom + LocalBottomBarOverlayPadding.current,
                        ),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionGap),
                ) {
                    ProfileOverviewCard(
                        profile = academicProfile,
                        calendar = calendar,
                        signature = customization.signature,
                    )

                    CampusServicesSection(
                        wanxiaoCard = wanxiaoCard,
                        onOpenAcademic = onOpenAcademic,
                        onOpenCampusCard = onOpenCampusCard,
                    )

                    AnimatedVisibility(
                        visible = account.initialized && !account.casConnected && !account.zfConnected,
                        enter = expandVertically(if (reduceMotion) snap() else AppMotion.panelSpec()) +
                            fadeIn(if (reduceMotion) snap() else AppMotion.navFadeInSpec()),
                        exit = shrinkVertically(if (reduceMotion) snap() else AppMotion.panelSpec(180)) +
                            fadeOut(if (reduceMotion) snap() else AppMotion.navFadeOutSpec()),
                    ) {
                        LoginPromptCard(onLogin = { onOpenLogin(AuthKind.CAS) })
                    }

                    AccountsSection(
                        account = account,
                        wanxiaoCard = wanxiaoCard,
                        accountNowMillis = accountNowMillis,
                        connectedCount = connectedCount,
                        onOpenLogin = onOpenLogin,
                        onOpenCampusCard = onOpenCampusCard,
                        onRequestSignOut = { pendingSignOut = it },
                        onRequestWanxiaoSignOut = { pendingWanxiaoSignOut = true },
                    )
                }
            }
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

    if (showProfileEditor) {
        MeProfileEditSheet(
            initialSignature = customization.signature,
            avatarInitial = avatarInitial,
            avatarPhoto = avatarPhoto,
            coverPhoto = coverPhoto,
            editorState = editorState,
            onDismiss = { showProfileEditor = false },
            onPickAvatar = {
                avatarPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onResetAvatar = viewModel::resetAvatar,
            onPickCover = {
                coverPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onResetCover = viewModel::resetCover,
            onSaveSignature = viewModel::saveSignature,
        )
    }
}

private fun avatarInitialOf(name: String): String {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return "校"
    val end = runCatching { trimmed.offsetByCodePoints(0, 1) }
        .getOrDefault(1)
        .coerceIn(1, trimmed.length)
    return trimmed.substring(0, end).uppercase()
}

// ── 资料大卡片：个性签名 + 学号/学院/学籍状态 + 学期进度 ─────────────────────────────

@Composable
private fun ProfileOverviewCard(
    profile: ZfStudentProfile?,
    calendar: ZfCalendarInfo?,
    signature: String,
) {
    PrecisionSurface(
        shape = ProfileCardShape,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.CardPadding),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(AppRadii.Fine),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(26.dp),
                ) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        MorphIcon(
                            icon = AppIcons.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            size = 15.dp,
                            active = true,
                        )
                    }
                }
                Text(
                    text = "个性签名",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = signature.ifBlank { ME_DEFAULT_SIGNATURE },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(14.dp))
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(14.dp))

            if (profile != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        InfoLabel("学号")
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = profile.studentId.trim().ifBlank { "待同步" },
                            style = MaterialTheme.typography.titleSmall.tabular(),
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.End,
                    ) {
                        InfoLabel("学籍状态")
                        Spacer(Modifier.height(4.dp))
                        StatusPill(
                            text = profile.status.trim().ifBlank { "已同步" },
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            showDot = true,
                            dotColor = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                ProfileInfoRow(
                    label = "学院",
                    value = profile.college.trim().ifBlank { "待同步" },
                )
                Spacer(Modifier.height(10.dp))
                ProfileInfoRow(
                    label = "专业",
                    value = profile.major.trim().ifBlank { "待同步" },
                )
                Spacer(Modifier.height(10.dp))
                ProfileInfoRow(
                    label = "班级",
                    value = profile.className.trim().ifBlank { "待同步" },
                )
            } else {
                Surface(
                    shape = SoftPanelShape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(AppRadii.Control),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                MorphIcon(
                                    icon = AppIcons.School,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    size = 20.dp,
                                    active = true,
                                )
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "学籍信息待同步",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "登录后同步学籍信息",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            calendar?.let { cal ->
                Spacer(Modifier.height(14.dp))
                SemesterProgressPanel(calendar = cal)
            }
        }
    }
}

@Composable
private fun InfoLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ProfileInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .width(58.dp)
                .padding(top = 2.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SemesterProgressPanel(calendar: ZfCalendarInfo) {
    val totalWeeks = calendar.totalWeeks.coerceAtLeast(1)
    val currentWeek = calendar.currentWeek().coerceIn(1, totalWeeks)
    val targetProgress = (currentWeek.toFloat() / totalWeeks.toFloat()).coerceIn(0f, 1f)
    val reduceMotion = rememberReduceMotion()
    val progress by animateFloatAsState(
        targetValue = targetProgress,
        animationSpec = if (reduceMotion) snap() else AppMotion.panelSpec(320),
        label = "semester_progress",
    )
    Surface(
        shape = SoftPanelShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MorphIcon(
                    icon = AppIcons.CalendarMonth,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    size = 17.dp,
                    active = true,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = calendar.termLabel,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "第 $currentWeek/$totalWeeks 周",
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(9.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
        }
    }
}

// ── 校园服务宫格：学业/成绩 + 校园卡 ─────────────────────────────────────────────────

@Composable
private fun CampusServicesSection(
    wanxiaoCard: MeWanxiaoCardStatus,
    onOpenAcademic: () -> Unit,
    onOpenCampusCard: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ExpressiveSectionHeader(title = "校园服务")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ServiceTile(
                icon = AppIcons.Grade,
                title = "学业与成绩",
                subtitle = "成绩、考试与学业档案",
                iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
                iconTint = MaterialTheme.colorScheme.primary,
                onClick = onOpenAcademic,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            ServiceTile(
                icon = AppIcons.CreditCard,
                title = "校园卡",
                subtitle = campusCardTileSubtitle(wanxiaoCard),
                iconContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
                iconTint = MaterialTheme.colorScheme.tertiary,
                showConnectedDot = wanxiaoCard.connected,
                onClick = onOpenCampusCard,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }
    }
}

private fun campusCardTileSubtitle(status: MeWanxiaoCardStatus): String {
    if (!status.connected) return "点击绑定"
    val balance = status.snapshot?.totalBalance
    return if (balance != null) "余额 ¥${"%.2f".format(balance)}" else "查看账单"
}

@Composable
private fun ServiceTile(
    icon: MorphGlyph,
    title: String,
    subtitle: String,
    iconContainerColor: Color,
    iconTint: Color,
    showConnectedDot: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tileInteraction = remember { MutableInteractionSource() }
    PrecisionSurface(
        onClick = onClick,
        shape = ServiceTileShape,
        interactionSource = tileInteraction,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.CardPadding),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconMicroBadge(
                    showDot = showConnectedDot,
                    dotColor = MaterialTheme.colorScheme.tertiary,
                ) {
                    Surface(
                        shape = RoundedCornerShape(AppRadii.Nested),
                        color = iconContainerColor,
                        contentColor = iconTint,
                        modifier = Modifier.size(42.dp),
                    ) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            MorphIcon(
                                icon = icon,
                                contentDescription = null,
                                tint = iconTint,
                                size = 22.dp,
                                active = true,
                                interactionSource = tileInteraction,
                            )
                        }
                    }
                }
                MorphIcon(
                    icon = AppIcons.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    size = 18.dp,
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ── 未登录引导卡片 ────────────────────────────────────────────────────────────────

@Composable
private fun LoginPromptCard(onLogin: () -> Unit) {
    PrecisionSurface(
        shape = ProfileCardShape,
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        hairlineColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.CardPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(AppRadii.Nested),
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(42.dp),
            ) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    MorphIcon(
                        icon = AppIcons.AccountCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        size = 22.dp,
                        active = true,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "登录校园账号",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "同步门户与教务数据",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.80f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Button(
                onClick = onLogin,
                shape = CorporateButtonShape,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Text("去登录", fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            }
        }
    }
}

// ── 账号与身份分组卡片：统一认证 / 教务 / 完美校园 ─────────────────────────────────────

@Composable
private fun AccountsSection(
    account: AuthAccountInfo,
    wanxiaoCard: MeWanxiaoCardStatus,
    accountNowMillis: Long,
    connectedCount: Int,
    onOpenLogin: (AuthKind) -> Unit,
    onOpenCampusCard: () -> Unit,
    onRequestSignOut: (AuthKind) -> Unit,
    onRequestWanxiaoSignOut: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ExpressiveSectionHeader(
            title = "账号与身份",
            trailingText = "已连接 $connectedCount/3",
        )
        PrecisionSurface(
            shape = ProfileCardShape,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 16.dp),
            ) {
                AccountRowItem(
                    kind = AuthKind.CAS,
                    icon = AppIcons.AccountCircle,
                    connected = account.casConnected,
                    statusDetail = if (account.casConnected) {
                        listOfNotNull(
                            account.casAccountHint?.takeIf { it.isNotBlank() },
                            "已登录 · ${RelativeTime.formatAge(account.casIssuedAt, accountNowMillis)}",
                        ).joinToString(" · ")
                    } else {
                        "门户与办事服务"
                    },
                    onConnect = { onOpenLogin(AuthKind.CAS) },
                    onSignOut = { onRequestSignOut(AuthKind.CAS) },
                )

                AccountCardDivider()

                AccountRowItem(
                    kind = AuthKind.ZF,
                    icon = AppIcons.School,
                    connected = account.zfConnected,
                    statusDetail = if (account.zfConnected) {
                        listOfNotNull(
                            account.zfAccountHint?.takeIf { it.isNotBlank() },
                            "已登录 · ${RelativeTime.formatAge(account.zfLoginAt, accountNowMillis)}",
                        ).joinToString(" · ")
                    } else {
                        "课表与成绩"
                    },
                    onConnect = { onOpenLogin(AuthKind.ZF) },
                    onSignOut = { onRequestSignOut(AuthKind.ZF) },
                )

                AccountCardDivider()

                WanxiaoAccountRowItem(
                    status = wanxiaoCard,
                    onOpenCard = onOpenCampusCard,
                    onSignOut = onRequestWanxiaoSignOut,
                )
            }
        }
    }
}


@Composable
private fun AccountCardDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(vertical = 12.dp),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}

@Composable
private fun AccountIconBadge(
    icon: MorphGlyph,
    connected: Boolean,
    containerColor: Color,
    contentColor: Color,
) {
    IconMicroBadge(
        showDot = connected,
        dotColor = MaterialTheme.colorScheme.tertiary,
    ) {
        Surface(
            shape = RoundedCornerShape(AppRadii.Nested),
            color = containerColor,
            contentColor = contentColor,
            modifier = Modifier.size(42.dp),
        ) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                MorphIcon(
                    icon = icon,
                    contentDescription = null,
                    tint = contentColor,
                    size = 21.dp,
                    active = connected,
                )
            }
        }
    }
}

@Composable
private fun AccountActionButtons(
    primaryLabel: String,
    onPrimary: () -> Unit,
    dangerLabel: String,
    onDanger: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        HyperSecondaryButton(
            onClick = onPrimary,
            shape = CorporateButtonShape,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            modifier = Modifier.weight(1f),
        ) {
            Text(
                text = primaryLabel,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        HyperSecondaryButton(
            onClick = onDanger,
            shape = CorporateButtonShape,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            contentColor = MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(1f),
        ) {
            Text(
                text = dangerLabel,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AccountRowItem(
    kind: AuthKind,
    icon: MorphGlyph,
    connected: Boolean,
    statusDetail: String,
    onConnect: () -> Unit,
    onSignOut: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AccountIconBadge(
                icon = icon,
                connected = connected,
                containerColor = if (connected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                },
                contentColor = if (connected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = kind.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    StatusPill(
                        text = if (connected) "已登录" else "未登录",
                        containerColor = if (connected) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                        contentColor = if (connected) {
                            MaterialTheme.colorScheme.onTertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        showDot = true,
                        dotColor = if (connected) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                        },
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = statusDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!connected) {
                Button(
                    onClick = onConnect,
                    shape = CorporateButtonShape,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text("去登录", maxLines = 1, softWrap = false)
                }
            }
        }
        if (connected) {
            Spacer(Modifier.height(10.dp))
            AccountActionButtons(
                primaryLabel = "重新登录",
                onPrimary = onConnect,
                dangerLabel = "退出登录",
                onDanger = onSignOut,
            )
        }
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
    val balanceText = status.snapshot?.totalBalance?.let { "余额 ¥${"%.2f".format(it)}" }
    val detail = if (status.connected) {
        listOfNotNull(
            maskedPhone.takeIf { it.isNotBlank() },
            balanceText ?: "已绑定",
        ).joinToString(" · ")
    } else {
        "余额与消费记录"
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AccountIconBadge(
                icon = AppIcons.CreditCard,
                connected = status.connected,
                containerColor = if (status.connected) {
                    MaterialTheme.colorScheme.tertiaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                },
                contentColor = if (status.connected) {
                    MaterialTheme.colorScheme.tertiary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "完美校园",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    StatusPill(
                        text = if (status.connected) "已绑定" else "未绑定",
                        containerColor = if (status.connected) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                        contentColor = if (status.connected) {
                            MaterialTheme.colorScheme.onTertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        showDot = true,
                        dotColor = if (status.connected) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                        },
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!status.connected) {
                Button(
                    onClick = onOpenCard,
                    shape = CorporateButtonShape,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text("去绑定", maxLines = 1, softWrap = false)
                }
            }
        }
        if (status.connected) {
            Spacer(Modifier.height(10.dp))
            AccountActionButtons(
                primaryLabel = "查看账单",
                onPrimary = onOpenCard,
                dangerLabel = "解绑",
                onDanger = onSignOut,
            )
        }
    }
}
