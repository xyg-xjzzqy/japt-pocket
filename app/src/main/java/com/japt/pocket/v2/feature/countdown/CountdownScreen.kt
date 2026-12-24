package com.japt.pocket.v2.feature.countdown

import com.japt.pocket.v2.core.designsystem.AppRadii
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.data.countdown.CampusCountdown
import com.japt.pocket.v2.data.countdown.CountdownCategory
import com.japt.pocket.v2.data.countdown.CountdownPreset
import com.japt.pocket.v2.data.countdown.CountdownRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.inject.Inject

@HiltViewModel
class CountdownViewModel @Inject constructor(
    private val repo: CountdownRepository,
) : ViewModel() {

    val items: StateFlow<List<CampusCountdown>> = repo.observeAll().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
    )

    fun save(item: CampusCountdown) {
        viewModelScope.launch { repo.upsert(item) }
    }

    fun delete(id: String) {
        viewModelScope.launch { repo.delete(id) }
    }

    fun togglePin(id: String) {
        viewModelScope.launch { repo.togglePin(id) }
    }
}

/**
 * 以校园日和可选分类分组。无效日期仍归入“已过期”，避免一条坏记录让整个列表崩溃。
 * `today` 显式传入，跨午夜或设备不在校园时区时不会继续沿用旧分组。
 */
internal fun partitionCountdowns(
    items: List<CampusCountdown>,
    filter: CountdownCategory?,
    today: LocalDate,
): Pair<List<CampusCountdown>, List<CampusCountdown>> {
    val visible = if (filter == null) items else items.filter { it.category == filter }
    val (past, upcoming) = visible.partition { (it.daysRemaining(today) ?: -1L) < 0L }
    return upcoming to past
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CountdownScreen(
    onBack: () -> Unit,
    viewModel: CountdownViewModel = hiltViewModel(),
) {
    val items by viewModel.items.collectAsStateWithLifecycle()
    var filter by remember { mutableStateOf<CountdownCategory?>(null) }
    var editing by remember { mutableStateOf<CampusCountdown?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    var today by remember { mutableStateOf(CampusTime.today()) }
    LaunchedEffect(Unit) {
        while (isActive) {
            val current = CampusTime.today()
            if (current != today) today = current
            delay(60_000)
        }
    }
    val (upcoming, past) = remember(items, filter, today) {
        partitionCountdowns(items, filter, today)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("考试与 DDL 倒计时") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        MorphIcon(AppIcons.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showCreate = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                MorphIcon(AppIcons.Add, contentDescription = "添加倒计时")
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 快捷预设模板条
            item(key = "presets") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "一键添加常用倒计时",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CountdownRepository.QUICK_PRESETS.forEach { preset ->
                            AssistChip(
                                onClick = {
                                    editing = preset.toDraft()
                                    showCreate = true
                                },
                                leadingIcon = {
                                    MorphIcon(AppIcons.Add, contentDescription = null, size = 16.dp)
                                },
                                label = { Text(preset.title) },
                            )
                        }
                    }
                }
            }

            // 分类筛选
            item(key = "filter") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = filter == null,
                        onClick = { filter = null },
                        label = { Text("全部 (${items.size})") },
                    )
                    CountdownCategory.entries.forEach { cat ->
                        val count = items.count { it.category == cat }
                        FilterChip(
                            selected = filter == cat,
                            onClick = { filter = if (filter == cat) null else cat },
                            label = { Text("${cat.labelZh} ($count)") },
                        )
                    }
                }
            }

            if (upcoming.isEmpty() && past.isEmpty()) {
                item(key = "empty") {
                    EmptyStateCard(
                        icon = AppIcons.Timer,
                        title = "还没有考试或 DDL 倒计时",
                        message = "点上方快捷模板或右下角「+」，添加考试时间、考场座位或作业截止日期，临近时会自动在「今日」首屏置顶提醒。",
                        actionLabel = "添加第一条倒计时",
                        onAction = { showCreate = true },
                    )
                }
            } else {
                if (upcoming.isNotEmpty()) {
                    item(key = "sec_upcoming") {
                        Text(
                            text = "进行中 · ${upcoming.size} 项",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    items(upcoming, key = { it.id }) { item ->
                        CountdownItemCard(
                            item = item,
                            onClick = {
                                editing = item
                                showCreate = true
                            },
                            onTogglePin = { viewModel.togglePin(item.id) },
                        )
                    }
                }
                if (past.isNotEmpty()) {
                    item(key = "sec_past") {
                        Text(
                            text = "已结束 · ${past.size} 项",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    items(past, key = { it.id }) { item ->
                        CountdownItemCard(
                            item = item,
                            onClick = {
                                editing = item
                                showCreate = true
                            },
                            onTogglePin = { viewModel.togglePin(item.id) },
                        )
                    }
                }
            }
        }
    }

    if (showCreate) {
        CountdownEditorSheet(
            initial = editing,
            onDismiss = {
                showCreate = false
                editing = null
            },
            onSave = { saved ->
                viewModel.save(saved)
                showCreate = false
                editing = null
            },
            onDelete = editing?.takeIf { e -> items.any { it.id == e.id } }?.let { existing ->
                {
                    viewModel.delete(existing.id)
                    showCreate = false
                    editing = null
                }
            },
        )
    }
}

private fun CountdownPreset.toDraft(): CampusCountdown = CampusCountdown(
    title = title,
    category = category,
    date = CampusTime.today().plusDays(defaultDaysAhead).format(DateTimeFormatter.ISO_LOCAL_DATE),
    time = defaultTime,
    note = note,
)

@Composable
private fun CountdownItemCard(
    item: CampusCountdown,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
) {
    val days = item.daysRemaining() ?: 0L
    val urgent = days in 0L..7L
    val past = days < 0L
    val badgeBg = when {
        past -> MaterialTheme.colorScheme.surfaceContainerHigh
        urgent -> MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    val badgeFg = when {
        past -> MaterialTheme.colorScheme.onSurfaceVariant
        urgent -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onPrimaryContainer
    }

    Surface(
        onClick = onClick,
        shadowElevation = AppElevation.Card,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(AppRadii.Nested),
                color = badgeBg,
                contentColor = badgeFg,
                modifier = Modifier.size(width = 66.dp, height = 62.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val numberText = when {
                        days == 0L -> "今天"
                        days > 0L -> "$days"
                        else -> "${-days}"
                    }
                    Text(
                        text = numberText,
                        style = if (days == 0L) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall.tabular(),
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = when {
                            days == 0L -> item.time.ifBlank { "即将开始" }
                            days > 0L -> "天后"
                            else -> "天前"
                        },
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    StatusPill(
                        text = item.category.labelZh,
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val dateLine = listOf(item.date, item.time).filter { it.isNotBlank() }.joinToString(" ")
                Text(
                    text = dateLine,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (item.location.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        MorphIcon(
                            AppIcons.LocationOn,
                            contentDescription = null,
                            size = 14.dp,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = item.location,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (item.note.isNotBlank()) {
                    Text(
                        text = item.note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            IconButton(onClick = onTogglePin, modifier = Modifier.size(34.dp)) {
                MorphIcon(
                    icon = AppIcons.Star,
                    contentDescription = if (item.pinned) "取消置顶" else "置顶到首页",
                    tint = if (item.pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    size = 20.dp,
                    active = item.pinned,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun CountdownEditorSheet(
    initial: CampusCountdown?,
    onDismiss: () -> Unit,
    onSave: (CampusCountdown) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var title by remember { mutableStateOf(initial?.title.orEmpty()) }
    var category by remember { mutableStateOf(initial?.category ?: CountdownCategory.EXAM) }
    var date by remember {
        mutableStateOf(
            initial?.date?.ifBlank { null }
                ?: CampusTime.today().plusDays(14).format(DateTimeFormatter.ISO_LOCAL_DATE),
        )
    }
    var time by remember { mutableStateOf(initial?.time.orEmpty()) }
    var location by remember { mutableStateOf(initial?.location.orEmpty()) }
    var note by remember { mutableStateOf(initial?.note.orEmpty()) }
    var showDatePicker by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = if (onDelete != null) "编辑倒计时" else "新建考试 / DDL 倒计时",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )

            HyperTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("名称（如：高等数学期末考）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CountdownCategory.entries.forEach { cat ->
                    FilterChip(
                        selected = category == cat,
                        onClick = { category = cat },
                        label = { Text(cat.labelZh) },
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Surface(
                    shape = RoundedCornerShape(AppRadii.Control),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .weight(1.3f)
                        .clip(RoundedCornerShape(AppRadii.Control))
                        .clickable { showDatePicker = true },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MorphIcon(AppIcons.CalendarMonth, contentDescription = null, size = 18.dp, tint = MaterialTheme.colorScheme.primary)
                        Text(date, style = MaterialTheme.typography.bodyMedium.tabular())
                    }
                }
                HyperTextField(
                    value = time,
                    onValueChange = { time = it },
                    label = { Text("时间（如 09:00）") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }

            HyperTextField(
                value = location,
                onValueChange = { location = it },
                label = { Text("考场 / 地点 / 座位号（选填）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            HyperTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("备注提醒（选填）") },
                minLines = 2,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (onDelete != null) {
                    HyperSecondaryButton(onClick = onDelete) {
                        MorphIcon(AppIcons.Delete, contentDescription = null, size = 18.dp)
                        Spacer(Modifier.width(4.dp))
                        Text("删除")
                    }
                }
                Button(
                    onClick = {
                        val trimmed = title.trim()
                        if (trimmed.isNotEmpty()) {
                            onSave(
                                (initial ?: CampusCountdown(title = trimmed, date = date)).copy(
                                    title = trimmed,
                                    category = category,
                                    date = date,
                                    time = time.trim(),
                                    location = location.trim(),
                                    note = note.trim(),
                                ),
                            )
                        }
                    },
                    enabled = title.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("保存倒计时")
                }
            }
        }
    }

    if (showDatePicker) {
        val initialMillis = remember(date) {
            runCatching { LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
                .getOrElse { System.currentTimeMillis() }
        }
        val state = rememberDatePickerState(initialSelectedDateMillis = initialMillis)
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { ms ->
                        date = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()
                            .format(DateTimeFormatter.ISO_LOCAL_DATE)
                    }
                    showDatePicker = false
                }) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) { Text("取消") }
            },
        ) {
            DatePicker(state = state)
        }
    }
}
