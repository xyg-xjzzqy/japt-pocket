package com.japt.pocket.v2.feature.logistics

import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import com.japt.pocket.v2.core.designsystem.AppRadii
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import com.japt.pocket.v2.core.designsystem.HyperInlineAction
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.FreshnessBadge
import com.japt.pocket.v2.core.designsystem.HyperPullToRefreshBox
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.SkeletonListItems
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.data.logistics.GuestbookPost
import com.japt.pocket.v2.data.logistics.LostFoundItem
import com.japt.pocket.v2.data.logistics.RepairOrder
import com.japt.pocket.v2.data.logistics.SecondHandItem
import com.japt.pocket.v2.data.logistics.TradingCategory
import com.japt.pocket.v2.domain.auth.AuthKind

private val LOGISTICS_TABS = listOf("智能报修", "意见通", "失物招领", "二手市场")
private val GUESTBOOK_FILTERS = listOf("" to "全部", "留言" to "留言", "投诉" to "投诉", "建议" to "建议", "求助" to "求助")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogisticsScreen(
    initialTab: Int = 0,
    onBack: () -> Unit,
    onOpenLogin: (AuthKind) -> Unit,
    viewModel: LogisticsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var selectedTab by rememberSaveable { mutableIntStateOf(initialTab.coerceIn(0, 3)) }
    val snackbarHost = remember { SnackbarHostState() }

    var showCreateRepair by remember { mutableStateOf(false) }
    var showCreateGuestbook by remember { mutableStateOf(false) }
    var showCreateLost by remember { mutableStateOf(false) }
    var showCreateTrading by remember { mutableStateOf(false) }
    var cancelOrderTarget by remember { mutableStateOf<RepairOrder?>(null) }
    var rateOrderTarget by remember { mutableStateOf<RepairOrder?>(null) }
    var noteOrderTarget by remember { mutableStateOf<RepairOrder?>(null) }

    LaunchedEffect(selectedTab) {
        viewModel.onTabSelected(selectedTab)
    }
    LaunchedEffect(state.toastMessage) {
        val msg = state.toastMessage ?: return@LaunchedEffect
        snackbarHost.showSnackbar(msg)
        viewModel.clearToast()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("后勤与校园生活", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    AppleGlassBackButton(onBack)
                },
                actions = {
                    if (state.casConnected) {
                        TextButton(
                            onClick = {
                                when (selectedTab) {
                                    0 -> {
                                        viewModel.ensureAttrTreeLoaded()
                                        showCreateRepair = true
                                    }
                                    1 -> showCreateGuestbook = true
                                    2 -> showCreateLost = true
                                    else -> showCreateTrading = true
                                }
                            },
                        ) {
                            MorphIcon(AppIcons.Add, contentDescription = null, size = 18.dp)
                            Spacer(Modifier.width(3.dp))
                            Text(
                                when (selectedTab) {
                                    0 -> "报修"
                                    1 -> "写留言"
                                    2 -> "发布"
                                    else -> "卖闲置"
                                },
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { AppleCenterHudHost(snackbarHost) },
        containerColor = appScaffoldContainerColor(),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            PrimaryTabRow(selectedTabIndex = selectedTab) {
                LOGISTICS_TABS.forEachIndexed { idx, label ->
                    Tab(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        text = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }

            if (!state.casConnected || state.requiresLogin) {
                BoxLoginPrompt(onOpenLogin = { onOpenLogin(AuthKind.CAS) })
            } else {
                HyperPullToRefreshBox(
                    loading = state.loading,
                    onRefresh = { viewModel.refreshCurrent() },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    when (selectedTab) {
                        0 -> RepairOrdersTab(
                            state = state,
                            onCreateClick = {
                                viewModel.ensureAttrTreeLoaded()
                                showCreateRepair = true
                            },
                            onCancelClick = { cancelOrderTarget = it },
                            onRateClick = { rateOrderTarget = it },
                            onNoteClick = { noteOrderTarget = it },
                        )
                        1 -> GuestbookTab(
                            state = state,
                            onFilterSelect = viewModel::selectGuestbookFilter,
                            onPostClick = viewModel::openGuestbookDetail,
                            onCreateClick = { showCreateGuestbook = true },
                        )
                        2 -> LostFoundTab(
                            state = state,
                            onTypeSelect = viewModel::selectLostType,
                            onCreateClick = { showCreateLost = true },
                        )
                        else -> SecondHandTab(
                            state = state,
                            onCategorySelect = viewModel::selectTradingCategory,
                            onItemClick = viewModel::openTradingDetail,
                            onCreateClick = { showCreateTrading = true },
                        )
                    }
                }
            }
        }
    }

    // ── 弹窗与表单 Sheet ───────────────────────────────────────────────────────
    if (showCreateRepair) {
        CreateRepairSheet(
            attrTree = state.attrTree,
            profile = state.profile,
            submitting = state.submitting,
            uploadingPhoto = state.uploadingPhoto,
            onUploadPhoto = viewModel::uploadPhoto,
            onSubmit = { req -> viewModel.createRepairOrder(req) { showCreateRepair = false } },
            onDismiss = { showCreateRepair = false },
        )
    }

    if (showCreateGuestbook) {
        CreateGuestbookSheet(
            submitting = state.submitting,
            uploadingPhoto = state.uploadingPhoto,
            onUploadPhoto = viewModel::uploadPhoto,
            onSubmit = { type, msg, photos ->
                viewModel.createGuestbook(type, msg, photos) { showCreateGuestbook = false }
            },
            onDismiss = { showCreateGuestbook = false },
        )
    }

    if (showCreateLost) {
        CreateLostFoundSheet(
            initialTypeId = state.lostTypeId,
            profile = state.profile,
            submitting = state.submitting,
            uploadingPhoto = state.uploadingPhoto,
            onUploadPhoto = viewModel::uploadPhoto,
            onSubmit = { typeId, msg, linkman, tel, addr, photos ->
                viewModel.createLostFound(typeId, msg, linkman, tel, addr, photos) { showCreateLost = false }
            },
            onDismiss = { showCreateLost = false },
        )
    }

    if (showCreateTrading) {
        CreateSecondHandSheet(
            profile = state.profile,
            submitting = state.submitting,
            uploadingPhoto = state.uploadingPhoto,
            onUploadPhoto = viewModel::uploadPhoto,
            onSubmit = { req -> viewModel.createSecondHand(req) { showCreateTrading = false } },
            onDismiss = { showCreateTrading = false },
        )
    }

    state.selectedGuestbook?.let { post ->
        GuestbookDetailSheet(
            post = post,
            loading = state.detailLoading,
            submitting = state.submitting,
            onReply = { msg, clear -> viewModel.replyGuestbook(post.id, msg, clear) },
            onDismiss = viewModel::closeGuestbookDetail,
        )
    }

    state.selectedTrading?.let { item ->
        SecondHandDetailSheet(
            item = item,
            comments = state.tradingComments,
            loading = state.detailLoading,
            submitting = state.submitting,
            onComment = { msg, clear -> viewModel.commentSecondHand(item.id, msg, clear) },
            onDismiss = viewModel::closeTradingDetail,
        )
    }

    cancelOrderTarget?.let { order ->
        AlertDialog(
            onDismissRequest = { cancelOrderTarget = null },
            title = { Text("确认撤销报修工单？") },
            text = { Text("工单号 ${order.id} 撤销后将不再派单处理。") },
            confirmButton = {
                Button(
                    onClick = {
                        val oid = order.id
                        cancelOrderTarget = null
                        viewModel.cancelRepairOrder(oid)
                    },
                ) { Text("确认撤销") }
            },
            dismissButton = {
                TextButton(onClick = { cancelOrderTarget = null }) { Text("取消") }
            },
        )
    }

    noteOrderTarget?.let { order ->
        var noteText by remember(order.id) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { noteOrderTarget = null },
            title = { Text("给维修师傅留言") },
            text = {
                HyperTextField(
                    value = noteText,
                    onValueChange = { noteText = it },
                    placeholder = { Text("补充宿舍位置、方便上门时间等") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    enabled = noteText.isNotBlank() && !state.submitting,
                    onClick = {
                        viewModel.addOrderNote(order.id, noteText) { noteOrderTarget = null }
                    },
                ) { Text("发送") }
            },
            dismissButton = {
                TextButton(onClick = { noteOrderTarget = null }) { Text("取消") }
            },
        )
    }

    rateOrderTarget?.let { order ->
        RateRepairDialog(
            order = order,
            submitting = state.submitting,
            onSubmit = { star, repaired, review ->
                viewModel.rateRepairOrder(order.id, star, repaired, review) { rateOrderTarget = null }
            },
            onDismiss = { rateOrderTarget = null },
        )
    }
}

@Composable
private fun BoxLoginPrompt(onOpenLogin: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        EmptyStateCard(
            icon = AppIcons.Build,
            title = "登录校园账号",
            message = "登录后可使用报修、意见通、失物招领和二手市场。",
            actionLabel = "去登录",
            onAction = onOpenLogin,
        )
    }
}

@Composable
private fun RepairOrdersTab(
    state: LogisticsUiState,
    onCreateClick: () -> Unit,
    onCancelClick: (RepairOrder) -> Unit,
    onRateClick: (RepairOrder) -> Unit,
    onNoteClick: (RepairOrder) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "repair_hero") {
            BentoCard(
                modifier = Modifier.fillMaxWidth(),
                // 半透明容器会让底部阴影透出，视觉上像一圈很粗的描边；先混合成不透明底色并去掉阴影。
                containerColor = lerp(
                    MaterialTheme.colorScheme.surfaceContainerLow,
                    MaterialTheme.colorScheme.primaryContainer,
                    0.55f,
                ),
                elevation = 0.dp,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "后勤智能报修",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "宿舍水电、木工及宽带报修，实时查看处理进度",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Button(onClick = onCreateClick) {
                        Text("发起报修")
                    }
                }
                if (state.updatedAtMillis > 0L) {
                    Spacer(Modifier.height(10.dp))
                    FreshnessBadge(updatedAtMillis = state.updatedAtMillis)
                }
            }
        }

        if (state.error != null && state.repairOrders.isEmpty()) {
            item(key = "repair_err") {
                ErrorStateCard(title = "加载失败", message = state.error)
            }
        } else if (state.loading && state.repairOrders.isEmpty()) {
            item(key = "repair_skel") { SkeletonListItems(count = 3) }
        } else if (state.repairOrders.isEmpty()) {
            item(key = "repair_empty") {
                EmptyStateCard(
                    icon = AppIcons.Build,
                    title = "暂无报修工单",
                    message = "宿舍设施或网络出现故障时，可点击上方按钮一键发起报修。",
                    actionLabel = "立即报修",
                    onAction = onCreateClick,
                )
            }
        } else {
            items(state.repairOrders, key = { it.id }) { order ->
                RepairOrderCard(
                    order = order,
                    onCancel = { onCancelClick(order) },
                    onRate = { onRateClick(order) },
                    onNote = { onNoteClick(order) },
                )
            }
        }
    }
}

@Composable
private fun RepairOrderCard(
    order: RepairOrder,
    onCancel: () -> Unit,
    onRate: () -> Unit,
    onNote: () -> Unit,
) {
    val (pillBg, pillFg) = when (order.status) {
        0, 1 -> Color(0xFFFEF3C7) to Color(0xFFB45309)
        2 -> Color(0xFFDCFCE7) to Color(0xFF15803D)
        3 -> Color(0xFFDBEAFE) to Color(0xFF1D4ED8)
        else -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
    }
    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            StatusPill(text = order.statusLabel, containerColor = pillBg, contentColor = pillFg)
            Text(
                text = "单号 ${order.id}",
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(10.dp))
        if (order.school.isNotBlank()) {
            Text(
                text = order.school,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (order.isBroadband && order.projectName.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "宽带业务：${order.projectName}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            if (order.expectedTime.isNotBlank()) {
                Text(
                    text = "预约上门：${order.expectedTime}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else if (order.items.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            order.items.forEachIndexed { idx, sub ->
                Text(
                    text = "${idx + 1}. ${sub.displayLabel()}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        if (order.remarks.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "备注：${order.remarks}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (order.canCancel || order.canRate || order.star > 0) {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (order.canCancel) {
                    HyperInlineAction(
                        onClick = onNote,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = MaterialTheme.colorScheme.primary,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        textStyle = MaterialTheme.typography.labelMedium,
                    ) {
                        Text("工单留言", maxLines = 1, softWrap = false)
                    }
                    HyperInlineAction(
                        onClick = onCancel,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = MaterialTheme.colorScheme.primary,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        textStyle = MaterialTheme.typography.labelMedium,
                    ) {
                        Text("撤销工单", maxLines = 1, softWrap = false)
                    }
                }
                if (order.canRate) {
                    HyperInlineAction(
                        onClick = onRate,
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        textStyle = MaterialTheme.typography.labelMedium,
                    ) {
                        Text("评价维修", maxLines = 1, softWrap = false)
                    }
                } else if (order.star > 0) {
                    StatusPill(
                        text = "已评 ${order.star} 星",
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }
    }
}

@Composable
private fun GuestbookTab(
    state: LogisticsUiState,
    onFilterSelect: (String) -> Unit,
    onPostClick: (GuestbookPost) -> Unit,
    onCreateClick: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "gb_chips") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GUESTBOOK_FILTERS.forEach { (code, label) ->
                    FilterChip(
                        selected = state.guestbookFilter == code,
                        onClick = { onFilterSelect(code) },
                        label = { Text(label) },
                    )
                }
            }
        }
        if (state.error != null && state.guestbook.isEmpty()) {
            item(key = "gb_err") { ErrorStateCard(title = "加载失败", message = state.error) }
        } else if (state.loading && state.guestbook.isEmpty()) {
            item(key = "gb_skel") { SkeletonListItems(count = 4) }
        } else if (state.guestbook.isEmpty()) {
            item(key = "gb_empty") {
                EmptyStateCard(
                    icon = AppIcons.Forum,
                    title = "暂无留言内容",
                    message = "对食堂、宿管、校园设施有建议或求助？欢迎随时发声。",
                    actionLabel = "发表留言",
                    onAction = onCreateClick,
                )
            }
        } else {
            items(state.guestbook, key = { it.id }) { post ->
                BentoCard(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onPostClick(post) },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (post.isTop) {
                            StatusPill(
                                text = "置顶",
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                        StatusPill(
                            text = post.type,
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = "${post.replyCount} 条回复",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = post.msg,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = listOf(post.uname, post.school).filter { it.isNotBlank() }.joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = post.timeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LostFoundTab(
    state: LogisticsUiState,
    onTypeSelect: (String) -> Unit,
    onCreateClick: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "lost_switch") {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = state.lostTypeId == "1",
                    onClick = { onTypeSelect("1") },
                    label = { Text("招领启事", maxLines = 1, softWrap = false) },
                )
                FilterChip(
                    selected = state.lostTypeId == "2",
                    onClick = { onTypeSelect("2") },
                    label = { Text("寻物启事", maxLines = 1, softWrap = false) },
                )
            }
        }
        if (state.error != null && state.lostFoundItems.isEmpty()) {
            item(key = "lost_err") { ErrorStateCard(title = "加载失败", message = state.error) }
        } else if (state.loading && state.lostFoundItems.isEmpty()) {
            item(key = "lost_skel") { SkeletonListItems(count = 4) }
        } else if (state.lostFoundItems.isEmpty()) {
            item(key = "lost_empty") {
                EmptyStateCard(
                    icon = AppIcons.FindLost,
                    title = if (state.lostTypeId == "2") "暂无寻物启事" else "暂无招领启事",
                    message = "丢失或拾获校园卡、耳机、水杯等物品，可在此发布信息。",
                    actionLabel = "立即发布",
                    onAction = onCreateClick,
                )
            }
        } else {
            items(state.lostFoundItems, key = { it.id }) { item ->
                BentoCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        StatusPill(
                            text = item.typeLabel,
                            containerColor = if (item.typeId == "2") {
                                Color(0xFFFEF3C7)
                            } else {
                                Color(0xFFDCFCE7)
                            },
                            contentColor = if (item.typeId == "2") {
                                Color(0xFFB45309)
                            } else {
                                Color(0xFF15803D)
                            },
                        )
                        if (item.createDate.isNotBlank()) {
                            Text(
                                text = item.createDate,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(text = item.message, style = MaterialTheme.typography.bodyMedium)
                    val contact = listOf(item.linkman, item.tel, item.address)
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                    if (contact.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = contact,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SecondHandTab(
    state: LogisticsUiState,
    onCategorySelect: (String) -> Unit,
    onItemClick: (SecondHandItem) -> Unit,
    onCreateClick: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "trade_cats") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TradingCategory.entries.forEach { cat ->
                    FilterChip(
                        selected = state.tradingCategory == cat.code,
                        onClick = { onCategorySelect(cat.code) },
                        label = { Text(cat.label) },
                    )
                }
            }
        }
        if (state.error != null && state.secondHand.isEmpty()) {
            item(key = "trade_err") { ErrorStateCard(title = "加载失败", message = state.error) }
        } else if (state.loading && state.secondHand.isEmpty()) {
            item(key = "trade_skel") { SkeletonListItems(count = 4) }
        } else if (state.secondHand.isEmpty()) {
            item(key = "trade_empty") {
                EmptyStateCard(
                    icon = AppIcons.Storefront,
                    title = "当前分类暂无闲置宝贝",
                    message = "毕业出书、出闲置数码或代步车，可点击右上角免费发布。",
                    actionLabel = "发布闲置",
                    onAction = onCreateClick,
                )
            }
        } else {
            items(state.secondHand, key = { it.id }) { item ->
                BentoCard(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onItemClick(item) },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusPill(
                            text = item.categoryLabel,
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        if (item.degree.isNotBlank()) {
                            Spacer(Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(AppRadii.Pill),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            ) {
                                Text(
                                    text = item.degree,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        if (item.price.isNotBlank()) {
                            Text(
                                text = "¥${item.price}",
                                style = MaterialTheme.typography.titleMedium.tabular(),
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFEA580C),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = item.content,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = listOf(item.linkman, item.tradingWay, item.school)
                                .filter { it.isNotBlank() }
                                .joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "浏览 ${item.hits} · 留言 ${item.reviewCount}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
