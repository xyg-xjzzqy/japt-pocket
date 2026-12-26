package com.japt.pocket.v2.feature.train

import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import com.japt.pocket.v2.core.designsystem.AppRadii
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import com.japt.pocket.v2.core.designsystem.sheetImeAndNavBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.LoadingStateCard
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.core.time.TrafficTime
import com.japt.pocket.v2.domain.traffic.TrainStation
import com.japt.pocket.v2.domain.traffic.TrainTicket
import com.japt.pocket.v2.domain.traffic.TrainTicketFormatting
import kotlinx.coroutines.delay
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrainTicketsScreen(
    onBack: () -> Unit,
    viewModel: TrainTicketsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    var showDatePicker by remember { mutableStateOf(false) }
    var stationField by remember { mutableStateOf<StationField?>(null) }
    val dateFormatter = remember { DateTimeFormatter.ofPattern("M月d日 EEE", Locale.CHINA) }
    val updateTimeFormatter = remember { DateTimeFormatter.ofPattern("HH:mm") }

    LaunchedEffect(lifecycleOwner, viewModel) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                viewModel.refreshBusinessDate()
                val now = System.currentTimeMillis()
                val nextMidnight = TrafficTime.startOfDayMillis(TrafficTime.dateAt(now).plusDays(1))
                delay((nextMidnight - now).coerceAtLeast(1_000L))
            }
        }
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("火车票查询", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "铁路12306实时余票",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    AppleGlassBackButton(onBack)
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = 36.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "search_panel") {
                SearchPanelCard(
                    state = state,
                    dateLabel = dateFormatter.format(state.date),
                    onPickFrom = { stationField = StationField.FROM },
                    onPickTo = { stationField = StationField.TO },
                    onSwap = viewModel::swapStations,
                    onPickDate = { showDatePicker = true },
                    onToggleStudent = viewModel::toggleStudentTicket,
                    onSearch = viewModel::search,
                    onRetryStations = viewModel::loadStations,
                )
            }

            if (!state.hasSearched) {
                item(key = "tips") {
                    QueryTipsCard()
                }
            } else {
                item(key = "result_header") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "查询结果",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (state.tickets.isNotEmpty()) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "${state.tickets.size} 趟",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            state.updatedAtMillis?.let { updatedAt ->
                                Text(
                                    text = "${updateTimeFormatter.format(java.time.Instant.ofEpochMilli(updatedAt).atZone(java.time.ZoneId.systemDefault()))} 更新",
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (state.searching && state.tickets.isNotEmpty()) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            )
                        }
                    }
                }

                when {
                    state.searching && state.tickets.isEmpty() -> item(key = "loading") {
                        LoadingStateCard(
                            title = "正在查询余票",
                            subtitle = "正在连接铁路12306，请稍候…",
                        )
                    }

                    state.error != null && state.tickets.isEmpty() -> item(key = "error") {
                        ErrorStateCard(
                            title = "查询未成功",
                            message = state.error.orEmpty(),
                            primaryLabel = "重新查询",
                            onPrimary = viewModel::search,
                        )
                    }

                    state.tickets.isEmpty() && state.error == null && !state.searching -> item(key = "empty") {
                        EmptyStateCard(
                            icon = AppIcons.TrainFront,
                            title = "暂未找到车次",
                            message = "该日期和区间没有返回可查询车次，可以换个日期或车站再试。",
                            actionLabel = "重新查询",
                            onAction = viewModel::search,
                        )
                    }
                }

                if (state.error != null && state.tickets.isNotEmpty()) {
                    item(key = "refresh_error") {
                        ErrorStateCard(
                            title = "余票刷新失败，下面保留上次结果",
                            message = state.error.orEmpty(),
                            primaryLabel = "重试",
                            onPrimary = viewModel::search,
                        )
                    }
                }

                itemsIndexed(
                    items = state.tickets,
                    key = { index, ticket ->
                        "${ticket.trainCode}_${ticket.trainNo}_${ticket.fromStation}_${ticket.toStation}_${ticket.arriveTime}_$index"
                    },
                ) { _, ticket ->
                    TrainTicketCard(ticket)
                }

                if (state.updatedAtMillis != null) {
                    item(key = "source_footer") {
                        Text(
                            text = "余票数据来自铁路12306，实际以官方为准；本页仅提供查询，购票请前往12306。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
    }

    if (showDatePicker) {
        val todayStartUtc = remember(state.today) {
            state.today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        }
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = state.date.coerceAtLeast(state.today)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli(),
            selectableDates = remember(todayStartUtc) {
                object : SelectableDates {
                    override fun isSelectableDate(utcTimeMillis: Long): Boolean =
                        utcTimeMillis >= todayStartUtc
                }
            },
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            val picked = java.time.Instant.ofEpochMilli(millis)
                                .atZone(ZoneOffset.UTC)
                                .toLocalDate()
                            viewModel.selectDate(picked)
                        }
                        showDatePicker = false
                    },
                ) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) { Text("取消") }
            },
        ) {
            DatePicker(state = datePickerState)
        }
    }

    stationField?.let { field ->
        key(field) {
            StationPickerSheet(
                field = field,
                stations = state.stations,
                selectedCode = if (field == StationField.FROM) state.from?.telecode else state.to?.telecode,
                loading = state.stationsLoading,
                error = state.stationsError,
                onRetry = viewModel::loadStations,
                onSelect = { station ->
                    viewModel.selectStation(field, station)
                    stationField = null
                },
                onDismiss = { stationField = null },
            )
        }
    }
}

@Composable
private fun SearchPanelCard(
    state: TrainTicketsUiState,
    dateLabel: String,
    onPickFrom: () -> Unit,
    onPickTo: () -> Unit,
    onSwap: () -> Unit,
    onPickDate: () -> Unit,
    onToggleStudent: () -> Unit,
    onSearch: () -> Unit,
    onRetryStations: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val canSwap = state.from != null && state.to != null
    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                onClick = onPickDate,
                shape = RoundedCornerShape(AppRadii.Nested),
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MorphIcon(AppIcons.CalendarMonth, contentDescription = null, size = 18.dp)
                    Text(
                        text = dateLabel,
                        style = MaterialTheme.typography.labelLarge.tabular(),
                        fontWeight = FontWeight.SemiBold,
                    )
                    MorphIcon(AppIcons.ExpandMore, contentDescription = null, size = 16.dp)
                }
            }
            Spacer(Modifier.weight(1f))
            FilterChip(
                selected = state.studentTicket,
                onClick = onToggleStudent,
                label = { Text("学生票") },
                leadingIcon = if (state.studentTicket) {
                    { MorphIcon(AppIcons.Check, contentDescription = null, size = 15.dp) }
                } else {
                    null
                },
                shape = RoundedCornerShape(AppRadii.Control),
            )
        }

        Spacer(Modifier.height(14.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StationButton(
                label = "出发站",
                station = state.from,
                loading = state.stationsLoading,
                onClick = onPickFrom,
                modifier = Modifier.weight(1f),
            )
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                IconButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSwap()
                    },
                    enabled = canSwap,
                    modifier = Modifier.size(42.dp),
                ) {
                    MorphIcon(
                        icon = AppIcons.SwapVert,
                        contentDescription = "交换出发站和到达站",
                        size = 20.dp,
                        tint = if (canSwap) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.28f)
                        },
                    )
                }
            }
            StationButton(
                label = "到达站",
                station = state.to,
                loading = state.stationsLoading,
                onClick = onPickTo,
                alignEnd = true,
                modifier = Modifier.weight(1f),
            )
        }

        if (state.stationsError != null) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MorphIcon(
                    icon = AppIcons.ErrorOutline,
                    contentDescription = null,
                    size = 17.dp,
                    tint = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = state.stationsError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onRetryStations, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("重试")
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Button(
            onClick = onSearch,
            enabled = !state.searching && !state.stationsLoading,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            shape = RoundedCornerShape(AppRadii.Container),
            contentPadding = PaddingValues(horizontal = 18.dp),
        ) {
            if (state.searching) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = LocalContentColor.current,
                )
                Spacer(Modifier.width(9.dp))
                Text("正在查询…", fontWeight = FontWeight.SemiBold)
            } else {
                MorphIcon(
                    icon = AppIcons.Search,
                    contentDescription = null,
                    size = 19.dp,
                    tint = LocalContentColor.current,
                )
                Spacer(Modifier.width(8.dp))
                Text("查询余票", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun StationButton(
    label: String,
    station: TrainStation?,
    loading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    alignEnd: Boolean = false,
) {
    val alignment = if (alignEnd) Alignment.End else Alignment.Start
    val textAlign = if (alignEnd) TextAlign.End else TextAlign.Start
    Surface(
        onClick = onClick,
        enabled = !loading,
        modifier = modifier,
        shape = RoundedCornerShape(AppRadii.Container),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalAlignment = alignment,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = textAlign,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = when {
                    loading -> "加载中…"
                    station != null -> station.name
                    else -> "请选择"
                },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = if (station != null) FontWeight.Bold else FontWeight.Medium,
                color = if (station != null) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = textAlign,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun QueryTipsCard() {
    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = RoundedCornerShape(AppRadii.Nested),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(44.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    MorphIcon(AppIcons.TrainFront, contentDescription = null, size = 23.dp, active = true)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    text = "查询小贴士",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "选好出发站和到达站，就能查看当天实时余票。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        TipLine("车站支持站名、全拼、简拼搜索，例如“吉安”“jian”“jax”。")
        Spacer(Modifier.height(8.dp))
        TipLine("车次卡会显示出发到达时刻、历时、车型及各个席别余票。")
        Spacer(Modifier.height(8.dp))
        TipLine("本页只查询余票；选票、下单和支付请前往铁路12306官方渠道。")
    }
}

@Composable
private fun TipLine(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .padding(top = 6.dp)
                .size(6.dp)
                .background(MaterialTheme.colorScheme.primary, CircleShape),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrainTicketCard(ticket: TrainTicket) {
    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(AppRadii.Badge),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) {
                Text(
                    text = ticket.trainCode,
                    style = MaterialTheme.typography.labelLarge.tabular(),
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
        text = TrainTicketFormatting.trainTypeLabel(ticket.trainCode),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            if (ticket.bookable) {
                StatusPill(
                    text = "可购票",
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    showDot = true,
                )
            } else {
                StatusPill(
                    text = "暂不可购",
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    showDot = true,
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = ticket.departTime,
                    fontSize = 28.sp,
                    lineHeight = 32.sp,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.headlineSmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = ticket.fromStation,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (ticket.startStation != ticket.fromStation) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "${ticket.startStation}始发",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Column(
                modifier = Modifier.width(80.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
        text = TrainTicketFormatting.formatTrainDuration(ticket.duration),
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(1.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                    MorphIcon(
                        icon = AppIcons.TrainFront,
                        contentDescription = null,
                        size = 17.dp,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(1.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "运行历时",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.End,
            ) {
                Text(
                    text = ticket.arriveTime,
                    fontSize = 28.sp,
                    lineHeight = 32.sp,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.headlineSmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
                Spacer(Modifier.height(3.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = ticket.toStation,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (ticket.arriveDayOffset > 0) {
                        Text(
                            text = "+${ticket.arriveDayOffset}天",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                if (ticket.endStation != ticket.toStation) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "${ticket.endStation}终到",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        HorizontalDivider(
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
        )
        Spacer(Modifier.height(12.dp))

        if (ticket.seats.isEmpty()) {
            Text(
                text = "暂未返回席别余票信息",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ticket.seats.forEach { seat ->
                    val waitlist = seat.availability.contains("候补")
                    val container = when {
                        seat.isAvailable -> MaterialTheme.colorScheme.primaryContainer
                        waitlist -> MaterialTheme.colorScheme.secondaryContainer
                        else -> MaterialTheme.colorScheme.surfaceContainerHigh
                    }
                    val content = when {
                        seat.isAvailable -> MaterialTheme.colorScheme.onPrimaryContainer
                        waitlist -> MaterialTheme.colorScheme.onSecondaryContainer
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Surface(
                        shape = RoundedCornerShape(AppRadii.Badge),
                        color = container,
                        contentColor = content,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text(
                                text = seat.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = content.copy(alpha = 0.82f),
                            )
                            Text(
                                text = seat.availability,
                                style = MaterialTheme.typography.labelMedium.tabular(),
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun StationPickerSheet(
    field: StationField,
    stations: List<TrainStation>,
    selectedCode: String?,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onSelect: (TrainStation) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember { mutableStateOf("") }
    val trimmedQuery = query.trim()
    val filtered = remember(trimmedQuery, stations) {
        if (trimmedQuery.isBlank()) emptyList() else TrainTicketFormatting.filterStations(stations, trimmedQuery).take(120)
    }
    val commonNames = remember { listOf("北京", "上海", "广州", "深圳", "杭州", "南京", "武汉", "长沙", "南昌", "吉安", "赣州", "九江") }
    val commonStations = remember(stations) {
        val byName = stations.associateBy { it.name }
        commonNames.mapNotNull { byName[it] }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .sheetImeAndNavBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            Text(
                text = if (field == StationField.FROM) "选择出发站" else "选择到达站",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "支持站名、全拼、简拼和电报码",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(12.dp))
            HyperTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("输入站名或拼音，如 吉安 / jax") },
                leadingIcon = {
                    MorphIcon(AppIcons.Search, contentDescription = null, size = 20.dp)
                },
                trailingIcon = if (query.isNotBlank()) {
                    {
                        IconButton(onClick = { query = "" }) {
                            MorphIcon(AppIcons.Close, contentDescription = "清空搜索", size = 18.dp)
                        }
                    }
                } else {
                    null
                },
                singleLine = true,
                shape = RoundedCornerShape(AppRadii.Container),
            )
            Spacer(Modifier.height(10.dp))

            when {
                loading -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("正在加载车站索引…", style = MaterialTheme.typography.bodyMedium)
                    }
                }

                error != null -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.height(8.dp))
                        TextButton(onClick = onRetry) { Text("重试") }
                    }
                }

                trimmedQuery.isBlank() -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(top = 8.dp),
                ) {
                    Text(
                        text = "常用车站",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        commonStations.forEach { station ->
                            val selected = station.telecode == selectedCode
                            Surface(
                                onClick = { onSelect(station) },
                                shape = RoundedCornerShape(AppRadii.Control),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                contentColor = if (selected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            ) {
                                Text(
                                    text = station.name,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    Text(
                        text = "不在常用列表里？在上方输入站名、全拼或简拼即可查找，全国 3400 多个客运站都支持。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }

                filtered.isEmpty() -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(top = 40.dp, start = 16.dp, end = 16.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(AppRadii.Container),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.size(52.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                MorphIcon(AppIcons.Search, contentDescription = null, size = 24.dp)
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "没有找到“$trimmedQuery”",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "试试完整站名、全拼或简拼，例如 吉安 / jian / jax。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                else -> LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(top = 2.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(items = filtered, key = { it.telecode }) { station ->
                        val selected = station.telecode == selectedCode
                        Surface(
                            onClick = { onSelect(station) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(AppRadii.Nested),
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            contentColor = if (selected) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = station.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "${station.pinyin} · ${station.shortPinyin} · ${station.telecode}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                                if (selected) {
                                    MorphIcon(
                                        icon = AppIcons.Check,
                                        contentDescription = "当前已选择",
                                        size = 19.dp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
