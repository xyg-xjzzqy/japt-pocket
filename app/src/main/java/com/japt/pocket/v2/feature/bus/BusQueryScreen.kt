package com.japt.pocket.v2.feature.bus

import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppRadii
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.HyperTextField
import com.japt.pocket.v2.core.designsystem.LoadingStateCard
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.domain.traffic.BusArrival
import com.japt.pocket.v2.domain.traffic.BusLine
import com.japt.pocket.v2.domain.traffic.BusLineBoard
import com.japt.pocket.v2.domain.traffic.BusNeighbourhood
import com.japt.pocket.v2.domain.traffic.BusStation
import com.japt.pocket.v2.domain.traffic.BusStationBoard
import com.japt.pocket.v2.domain.traffic.BusStop
import com.japt.pocket.v2.domain.traffic.BusVehicle

/**
 * 公交查询：附近实时到站、线路/地点搜索、线路动态与站牌详情。
 * 实时数据来自官方公开接口；没有可靠数据时保留空态，不推算或编造到站时间。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BusQueryScreen(
    onBack: () -> Unit,
    viewModel: BusQueryViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        if (result.values.any { it } || context.hasBusLocationPermission()) {
            viewModel.useMyLocation()
        } else {
            viewModel.onLocationPermissionDenied()
        }
    }
    val requestLocation = {
        if (context.hasBusLocationPermission()) {
            viewModel.useMyLocation()
        } else {
            permissionLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            )
        }
    }
    LaunchedEffect(state.city?.id) {
        if (state.city != null) viewModel.loadNearbyDefault()
    }
    val query = state.query.trim()
    val filteredLines = remember(state.lines, state.remoteLines, query) {
        (state.remoteLines + state.lines.filterNot { local -> state.remoteLines.any { it.identity == local.identity } })
            .filter { query.isEmpty() || it.name.contains(query, ignoreCase = true) || it.start.contains(query) || it.end.contains(query) }
    }
    var expandedNeighbourhoods by remember(state.city?.id) { mutableStateOf(setOf<String>()) }
    var showAllLines by remember(state.city?.id) { mutableStateOf(false) }
    var showCityPicker by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("公交查询", fontWeight = FontWeight.SemiBold)
                        Text(
                            "实时到站 · 动态车辆 · 途经站牌",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = { AppleGlassBackButton(onBack) },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "search") {
                BentoCard(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                state.city?.name?.let { "当前城市 · $it" } ?: "选择查询城市",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "按线路、目的地或站名查找",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { showCityPicker = true }) { Text("切换城市", maxLines = 1, softWrap = false) }
                    }
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                    Spacer(Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        HyperTextField(
                            value = state.query,
                            onValueChange = viewModel::setQuery,
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text("搜索线路 / 站点 / 目的地") },
                            leadingIcon = { MorphIcon(AppIcons.Search, null) },
                            singleLine = true,
                            trailingIcon = if (state.query.isNotBlank()) {
                                { IconButton(onClick = { viewModel.setQuery("") }) { MorphIcon(AppIcons.Close, "清空搜索") } }
                            } else {
                                null
                            },
                        )
                        if (query.isNotEmpty()) {
                            Text(
                                when {
                                    state.stationSearchLoading -> "正在查询“$query”…"
                                    state.stationSearchError != null -> state.stationSearchError.orEmpty()
                                    else -> "找到 ${filteredLines.size} 条线路、${state.stations.size} 个站点"
                                },
                                Modifier.padding(horizontal = 4.dp),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (state.stationSearchError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (state.citiesError != null && state.cities.isEmpty()) {
                item(key = "cities-error") {
                    ErrorStateCard(
                        title = "城市列表暂不可用",
                        message = state.citiesError.orEmpty(),
                        primaryLabel = "重试",
                        onPrimary = viewModel::loadCities,
                    )
                }
            }

            if (query.isEmpty()) {
                item(key = "nearby-header") {
                    BusSectionHeader(
                        title = "附近站点",
                        subtitle = state.nearbyLabel,
                        badge = if (state.nearby.isNotEmpty()) "${state.nearby.size} 站" else null,
                    )
                }
                when {
                    state.nearbyLoading && state.nearby.isEmpty() -> item(key = "nearby-loading") {
                        LoadingStateCard("正在查询附近公交到站…")
                    }
                    state.nearbyError != null && state.nearby.isEmpty() -> item(key = "nearby-error") {
                        ErrorStateCard(
                            title = "暂时拿不到附近到站",
                            message = state.nearbyError.orEmpty(),
                            primaryLabel = "重试",
                            onPrimary = viewModel::refreshNearby,
                        )
                    }
                    state.nearby.isEmpty() -> item(key = "nearby-empty") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            EmptyStateCard(
                                icon = AppIcons.BusFront,
                                title = if (state.nearbyLabel == "尚未定位") "尚未获取当前位置" else "附近暂无公交站",
                                message = if (state.nearbyLabel == "尚未定位") {
                                    "点击下方使用当前位置查询附近站点，也可以直接搜索线路与站名。"
                                } else {
                                    "可以定位到我的位置，或在上方直接搜索线路与站名。"
                                },
                            )
                            BusActionPill(
                                label = if (state.usingMyLocation) "已使用我的位置" else "定位到我的位置",
                                icon = AppIcons.LocationOn,
                                onClick = requestLocation,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (state.locationError != null) {
                                Text(
                                    state.locationError.orEmpty(),
                                    Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                    else -> {
                        item(key = "nearby-actions") {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                BusActionPill(
                                    label = if (state.usingMyLocation) "已使用我的位置" else "定位到我的位置",
                                    icon = AppIcons.LocationOn,
                                    onClick = requestLocation,
                                    modifier = Modifier.weight(1f),
                                )
                                BusActionPill(
                                    label = if (state.nearbyLoading) "刷新中…" else "刷新到站",
                                    icon = AppIcons.Refresh,
                                    onClick = viewModel::refreshNearby,
                                    enabled = !state.nearbyLoading,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (state.locationError != null || state.nearbyError != null) {
                                Text(
                                    state.locationError ?: state.nearbyError.orEmpty(),
                                    Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        items(state.nearby, key = { "nearby-${it.station.id}-${it.station.physicalId}" }) { near ->
                            NearbyStationCard(
                                item = near,
                                expanded = near.station.id in expandedNeighbourhoods,
                                onToggle = {
                                    expandedNeighbourhoods = if (near.station.id in expandedNeighbourhoods) {
                                        expandedNeighbourhoods - near.station.id
                                    } else {
                                        expandedNeighbourhoods + near.station.id
                                    }
                                },
                                onOpenStation = { viewModel.selectStation(near.station) },
                                onOpenLine = { board -> openBoardLine(viewModel, board) },
                            )
                        }
                    }
                }

                item(key = "lines-header") {
                    BusSectionHeader(
                        title = "全部线路",
                        subtitle = state.city?.name?.let { "$it · 首末班与起终点" } ?: "首末班与起终点",
                        badge = if (filteredLines.isNotEmpty()) "${filteredLines.size} 条" else null,
                    )
                }
                when {
                                    state.linesLoading && filteredLines.isEmpty() -> item(key = "lines-loading") {
                        LoadingStateCard("正在获取线路列表…")
                    }
                    state.linesError != null && filteredLines.isEmpty() -> item(key = "lines-error") {
                        ErrorStateCard(title = "线路列表加载失败", message = state.linesError.orEmpty(), primaryLabel = "重试", onPrimary = viewModel::loadLines)
                    }
                    filteredLines.isEmpty() -> item(key = "lines-empty") {
                        EmptyStateCard(icon = AppIcons.BusFront, title = "暂时没有线路", message = "换一个城市或稍后重试。")
                    }
                    else -> {
                        val visible = if (showAllLines) filteredLines else filteredLines.take(20)
                        items(visible, key = { "line-${it.identity}" }) { line ->
                            BusLineCard(line = line, onClick = { viewModel.selectLine(line) })
                        }
                        if (!showAllLines && filteredLines.size > 20) {
                            item(key = "lines-more") {
                                TextButton(onClick = { showAllLines = true }, modifier = Modifier.fillMaxWidth()) {
                                    Text("显示全部 ${filteredLines.size} 条线路")
                                }
                            }
                        }
                    }
                }
            } else {
                when {
                    state.stationSearchLoading -> item(key = "search-loading") { LoadingStateCard("正在搜索线路与站点…") }
                    state.stationSearchError != null && filteredLines.isEmpty() && state.stations.isEmpty() ->
                        item(key = "search-error") {
                            ErrorStateCard(title = "搜索暂不可用", message = state.stationSearchError.orEmpty(), primaryLabel = "重试", onPrimary = viewModel::retrySearch)
                        }
                    filteredLines.isEmpty() && state.stations.isEmpty() -> item(key = "search-empty") {
                        EmptyStateCard(icon = AppIcons.Search, title = "没有找到“$query”", message = "试试完整线路名、地标或减少关键词。")
                    }
                }
                if (state.stations.isNotEmpty()) {
                    item(key = "search-stations-header") {
                        BusSectionHeader(title = "匹配站点", subtitle = "点击查看该站牌的各线路到站")
                    }
                    items(state.stations, key = { "search-station-${it.id}-${it.physicalId}" }) { station ->
                        SimpleStationCard(station = station, onOpen = { viewModel.selectStation(station) })
                    }
                }
                if (filteredLines.isNotEmpty()) {
                    item(key = "search-lines-header") {
                        BusSectionHeader(title = "匹配线路", subtitle = "点击查看官方运营状态、车辆与站点")
                    }
                    items(filteredLines, key = { "search-line-${it.identity}" }) { line ->
                        BusLineCard(line = line, onClick = { viewModel.selectLine(line) })
                    }
                }
            }

            item(key = "data-note") {
                Text(
                    "到站信息来自车来了公开接口，以实际运行为准",
                    Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (showCityPicker) {
        BusCityPickerSheet(state = state, onDismiss = { showCityPicker = false }, onSelect = {
            showCityPicker = false
            viewModel.selectCity(it)
        })
    }
    val selectedLine = state.selectedLine
    if (selectedLine != null) {
        BusLineSheet(
            original = selectedLine,
            state = state,
            onRetry = { viewModel.selectLine(selectedLine) },
            onDismiss = viewModel::closeLine,
        )
    }
    val selectedStation = state.selectedStation
    if (selectedStation != null) {
        BusStationSheet(
            station = selectedStation,
            state = state,
            onRetry = { viewModel.selectStation(selectedStation) },
            onOpenLine = { board -> openBoardLine(viewModel, board) },
            onDismiss = viewModel::closeStation,
        )
    }
}

private fun openBoardLine(viewModel: BusQueryViewModel, board: BusLineBoard) {
    viewModel.closeStation()
    viewModel.selectLine(board.line)
}

private fun Context.hasBusLocationPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

@Composable
private fun BusSectionHeader(title: String, subtitle: String? = null, badge: String? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (badge != null) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                Text(badge, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun BusActionPill(label: String, icon: MorphGlyph, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = RoundedCornerShape(AppRadii.Nested),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            MorphIcon(icon, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun LineBadge(name: String) {
    Surface(shape = RoundedCornerShape(AppRadii.Control), color = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
        Text(name, Modifier.padding(horizontal = 10.dp, vertical = 6.dp), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun NearbyStationCard(
    item: BusNeighbourhood,
    expanded: Boolean,
    onToggle: () -> Unit,
    onOpenStation: () -> Unit,
    onOpenLine: (BusLineBoard) -> Unit,
) {
    BentoCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(item.station.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        BusPresentation.stationMeta(item.distanceMeters, item.lines.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onOpenStation) { Text("站牌") }
            }
            val visible = if (expanded) item.lines else item.lines.take(4)
            visible.forEachIndexed { index, board ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                BoardLineRow(board = board, onClick = { onOpenLine(board) })
            }
            if (item.lines.size > 4) {
                TextButton(onClick = onToggle, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Text(if (expanded) "收起线路" else "展开其余 ${item.lines.size - 4} 条线路")
                }
            }
        }
    }
}

@Composable
private fun BoardLineRow(board: BusLineBoard, onClick: () -> Unit) {
    Surface(onClick = onClick, color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(AppRadii.Control)) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 2.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                LineBadge(board.line.name)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(BusPresentation.directionLabel(board.line), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(BusPresentation.statusLabel(board.line, board.arrivals.isNotEmpty()), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(8.dp))
                MorphIcon(AppIcons.ChevronRight, null, Modifier.size(18.dp))
            }
            if (board.arrivals.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    board.arrivals.take(2).forEach { arrival ->
                        ArrivalChip(arrival)
                    }
                }
            }
            if (board.traffic.isNotBlank()) {
                Text("官方路况提示：${board.traffic}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ArrivalChip(arrival: BusArrival) {
    Surface(shape = RoundedCornerShape(AppRadii.Badge), color = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            MorphIcon(AppIcons.Schedule, null, Modifier.size(15.dp))
            Spacer(Modifier.width(5.dp))
            Text(BusPresentation.arrivalLabel(arrival), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun BusLineCard(line: BusLine, onClick: () -> Unit) {
    BentoCard(Modifier.fillMaxWidth(), onClick = onClick) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LineBadge(line.name)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(BusPresentation.directionLabel(line), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOf(line.start, line.end).filter { it.isNotBlank() }.joinToString(" → ").ifBlank { "起终点以官方线路详情为准" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (line.firstTime.isNotBlank() || line.lastTime.isNotBlank()) {
                    Text("首班 ${line.firstTime.ifBlank { "—" }} · 末班 ${line.lastTime.ifBlank { "—" }}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.width(8.dp))
            MorphIcon(AppIcons.ChevronRight, null, Modifier.size(20.dp))
        }
    }
}

@Composable
private fun SimpleStationCard(station: BusStation, onOpen: () -> Unit) {
    BentoCard(Modifier.fillMaxWidth(), onClick = onOpen) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) { MorphIcon(AppIcons.BusFront, null, Modifier.size(20.dp)) }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(station.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Text(
                    listOf(BusPresentation.distanceLabel(station.distanceMeters), "点击查看站牌").filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            MorphIcon(AppIcons.ChevronRight, null, Modifier.size(20.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BusCityPickerSheet(state: BusQueryUiState, onDismiss: () -> Unit, onSelect: (com.japt.pocket.v2.domain.traffic.BusCity) -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("选择城市", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text("线路与附近站点会随城市切换", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (state.citiesLoading && state.cities.isEmpty()) {
                LoadingStateCard("正在获取支持的城市…")
            } else if (state.citiesError != null && state.cities.isEmpty()) {
                ErrorStateCard("城市列表暂不可用", state.citiesError.orEmpty(), primaryLabel = "关闭", onPrimary = onDismiss)
            } else if (state.cities.isEmpty()) {
                EmptyStateCard(AppIcons.BusFront, "暂无可用城市", "请稍后重试。")
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.cities, key = { it.id }) { city ->
                        val selected = city.id == state.city?.id
                        Surface(
                            onClick = { onSelect(city) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(AppRadii.Nested),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                        ) {
                            Row(Modifier.padding(horizontal = 14.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(city.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                                if (selected) MorphIcon(AppIcons.CheckCircle, null, Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BusLineSheet(original: BusLine, state: BusQueryUiState, onRetry: () -> Unit, onDismiss: () -> Unit) {
    val detail = state.lineDetail
    val line = detail?.line ?: original
    val stops = detail?.stops?.takeIf { it.isNotEmpty() } ?: state.stops
    val vehicles = detail?.vehicles.orEmpty()
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 700.dp),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "line-title") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    LineBadge(line.name)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(BusPresentation.directionLabel(line), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text("实时信息来自官方公交数据 · 下拉查看完整站序", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item(key = "line-service") {
                Surface(shape = RoundedCornerShape(AppRadii.Card), color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            MorphIcon(AppIcons.BusFront, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(BusPresentation.statusLabel(line, state.stops.isNotEmpty() && detail?.vehicles?.isNotEmpty() == true), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        }
                        val facts = listOfNotNull(
                            line.price.takeIf { it.isNotBlank() }?.let { "票价 $it" },
                            line.stationCount.takeIf { it > 0 }?.let { "共 $it 站" },
                            line.intervalMinutes.takeIf { it >= 0 }?.let { if (it == 0) "间隔以官方为准" else "间隔约 $it 分钟" },
                        )
                        if (facts.isNotEmpty()) {
                            Text(facts.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                        }
                        if (line.firstTime.isNotBlank() || line.lastTime.isNotBlank()) {
                            Text("首班 ${line.firstTime.ifBlank { "—" }}  ·  末班 ${line.lastTime.ifBlank { "—" }}", style = MaterialTheme.typography.bodySmall)
                        }
                        val departure = detail?.departureNote.orEmpty().ifBlank { detail?.prediction.orEmpty() }
                        if (departure.isNotBlank()) {
                            Text("官方发车提示：$departure", style = MaterialTheme.typography.bodySmall)
                        }
                        if (detail?.tip?.isNotBlank() == true) {
                            Text(detail.tip, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            if (state.lineDetailLoading) {
                item(key = "detail-loading") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("正在更新动态车辆与站序…", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (state.lineDetailError != null) {
                item(key = "detail-error") {
                    ErrorStateCard(title = "线路详情未完整更新", message = state.lineDetailError.orEmpty(), primaryLabel = "重试", onPrimary = onRetry)
                }
            }
            item(key = "vehicles-title") { BusSectionHeader(title = "动态车辆", subtitle = "仅展示官方当前返回的车辆，不用车辆数推算等待时间", badge = if (vehicles.isNotEmpty()) "${vehicles.size} 辆" else null) }
            if (vehicles.isEmpty()) {
                item(key = "vehicles-empty") {
                    Text(
                        if (state.lineDetailLoading) "正在读取官方车辆…" else "官方暂未返回运行中的车辆，可能已收班、等待发车或车辆定位尚未上报。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                }
            } else {
                items(vehicles, key = { "vehicle-${it.identity}" }) { vehicle -> VehicleCard(vehicle) }
            }
            item(key = "stops-title") { BusSectionHeader(title = "途经站点", subtitle = if (detail?.targetOrder != null && detail.targetOrder > 0) "官方指示站序 ${detail.targetOrder}" else "按官方站序排列", badge = if (stops.isNotEmpty()) "${stops.size} 站" else null) }
            when {
                state.stopsLoading && stops.isEmpty() -> item(key = "stops-loading") { LoadingStateCard("正在获取途经站点…") }
                state.stopsError != null && stops.isEmpty() -> item(key = "stops-error") {
                    ErrorStateCard(title = "站点暂不可用", message = state.stopsError.orEmpty(), primaryLabel = "重试", onPrimary = onRetry)
                }
                stops.isEmpty() -> item(key = "stops-empty") { EmptyStateCard(AppIcons.BusFront, "暂无站点信息", "官方线路数据没有返回途经站。") }
                else -> itemsIndexedStops(stops = stops, nearOrder = detail?.nearOrder ?: -1)
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.itemsIndexedStops(stops: List<BusStop>, nearOrder: Int) {
    items(stops, key = { "stop-${it.order}-${it.id}-${it.name}" }) { stop ->
        StopTimelineRow(stop = stop, highlighted = nearOrder > 0 && stop.order == nearOrder)
    }
}

@Composable
private fun StopTimelineRow(stop: BusStop, highlighted: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(
            shape = CircleShape,
            color = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
            contentColor = if (highlighted) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.size(30.dp),
        ) {
            Box(contentAlignment = Alignment.Center) { Text(stop.order.toString(), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold) }
        }
        Spacer(Modifier.width(12.dp))
        Text(stop.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Normal)
        if (highlighted) {
            Spacer(Modifier.width(8.dp))
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.tertiaryContainer) {
                Text("车辆附近", Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun VehicleCard(vehicle: BusVehicle) {
    BentoCard(Modifier.fillMaxWidth(), containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) { MorphIcon(AppIcons.BusFront, null, Modifier.size(20.dp)) }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(vehicle.vehicleId.ifBlank { "官方动态车辆" }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(BusPresentation.vehicleHeadline(vehicle), style = MaterialTheme.typography.bodyMedium)
                if (vehicle.nextStopName.isNotBlank() && vehicle.detail.isNotBlank()) {
                    Text(
                        if (vehicle.nextStopOrder > 0) "下一站 · 第 ${vehicle.nextStopOrder} 站 ${vehicle.nextStopName}" else "下一站 · ${vehicle.nextStopName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (vehicle.updatedAt.isNotBlank()) {
                    Text("官方上报时间 ${vehicle.updatedAt}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BusStationSheet(station: BusStation, state: BusQueryUiState, onRetry: () -> Unit, onOpenLine: (BusLineBoard) -> Unit, onDismiss: () -> Unit) {
    val board: BusStationBoard? = state.stationBoard
    val lines = board?.lines?.takeIf { it.isNotEmpty() } ?: state.stationLines.map { BusLineBoard(it) }
    val loading = state.stationBoardLoading || state.stationLinesLoading
    val error = state.stationBoardError ?: state.stationLinesError
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 680.dp),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "station-title") {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(station.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(
                        "实时站牌 · 点击线路查看完整站序与车辆",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val facts = listOfNotNull(
                        BusPresentation.distanceLabel(station.distanceMeters).takeIf { it.isNotBlank() }?.let { "距你约 $it" },
                        board?.platformCount?.takeIf { it > 0 }?.let { "匹配 $it 个实体站牌" },
                    )
                    if (facts.isNotEmpty()) Text(facts.joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (state.stationBoardLoading) {
                item(key = "board-progress") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            }
            if (error != null) {
                item(key = "board-error") { ErrorStateCard(title = "站牌暂未完整加载", message = error, primaryLabel = "重试", onPrimary = onRetry) }
            }
            when {
                loading && lines.isEmpty() -> item(key = "board-loading") { LoadingStateCard("正在读取站牌实时到站…") }
                lines.isEmpty() && error == null -> item(key = "board-empty") { EmptyStateCard(AppIcons.BusFront, "暂无线路到站信息", "该站可能已收班，或官方暂未返回停靠线路。") }
                else -> {
                    item(key = "board-title") { BusSectionHeader(title = "本站各线路", subtitle = if (board != null) "同一实体站牌的多方向线路已合并展示" else "基础到站信息", badge = "${lines.size} 条") }
                    items(lines, key = { "board-${it.line.identity}" }) { item ->
                        BentoCard(Modifier.fillMaxWidth(), onClick = { onOpenLine(item) }) {
                            BoardLineRow(board = item, onClick = { onOpenLine(item) })
                        }
                    }
                }
            }
        }
    }
}
