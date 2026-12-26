package com.japt.pocket.v2.feature.schedule

import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.ExpressiveSectionHeader
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.data.prefs.BlockBorder
import com.japt.pocket.v2.data.prefs.CourseColorMode
import com.japt.pocket.v2.data.prefs.CourseTextMode
import com.japt.pocket.v2.data.prefs.GridDensity
import com.japt.pocket.v2.domain.schedule.TimeTable

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleSettingsScreen(
    onBack: () -> Unit,
    viewModel: ScheduleViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val sem = state.semester
    var startDate by remember(sem?.startDate) { mutableStateOf(sem?.startDate.orEmpty()) }
    var totalWeeks by remember(sem?.totalWeeks) { mutableStateOf((sem?.totalWeeks ?: 18).toString()) }
    val dateInvalid = startDate.isNotBlank() && TimeTable.parseDate(startDate.trim()) == null

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        snackbar.showSnackbar(msg)
        viewModel.consumeMessage()
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        snackbarHost = { AppleCenterHudHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("课表与作息设置") },
                navigationIcon = {
                    AppleGlassBackButton(onBack)
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (sem != null) {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                    ExpressiveSectionHeader(title = "当前学期参数")
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Text(sem.label, style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            HyperTextField(
                                value = startDate,
                                onValueChange = { startDate = it },
                                label = { Text("开学日期 (yyyy-MM-dd)") },
                                isError = dateInvalid,
                                supportingText = if (dateInvalid) ({ Text("格式如 2026-09-01") }) else null,
                                singleLine = true,
                                modifier = Modifier.weight(1.4f),
                            )
                            HyperTextField(
                                value = totalWeeks,
                                onValueChange = { totalWeeks = it.filter(Char::isDigit) },
                                label = { Text("总周数") },
                                singleLine = true,
                                modifier = Modifier.weight(0.8f),
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = {
                                viewModel.saveSemester(
                                    sem.copy(
                                        startDate = startDate.trim(),
                                        totalWeeks = (totalWeeks.toIntOrNull() ?: 18).coerceIn(1, 30),
                                    ),
                                )
                            },
                            enabled = !dateInvalid,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("保存学期设置")
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                ExpressiveSectionHeader(title = "本校官方作息时间")
                BentoCard(modifier = Modifier.fillMaxWidth()) {
                    val activeTt = state.activeTimeTable
                    Text(
                        activeTt?.name ?: "默认作息（08:15 起 10 节）",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(Modifier.height(8.dp))
                    activeTt?.slots?.forEachIndexed { idx, slot ->
                        if (idx > 0) HorizontalDivider(Modifier.padding(vertical = 4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("第 ${slot.index} 节 ${slot.label}".trim(), style = MaterialTheme.typography.bodySmall)
                            Text(slot.rangeText, style = MaterialTheme.typography.bodySmall.tabular())
                        }
                    }
                    if (state.timeTables.none { it.name.contains("夏季") }) {
                        Spacer(Modifier.height(12.dp))
                        HyperSecondaryButton(
                            onClick = viewModel::addSummerTimeTable,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("添加夏季作息（下午 14:30）", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                ExpressiveSectionHeader(title = "网格外观")
                BentoCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("显示周末（周六/周日）", style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = state.prefs.showWeekend, onCheckedChange = viewModel::setShowWeekend)
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("格子密度", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        GridDensity.entries.forEach { d ->
                            FilterChip(
                                selected = state.prefs.density == d,
                                onClick = { viewModel.setDensity(d) },
                                label = { Text(d.labelZh, maxLines = 1, softWrap = false) },
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("格内信息", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CourseTextMode.entries.forEach { m ->
                            FilterChip(
                                selected = state.prefs.courseTextMode == m,
                                onClick = { viewModel.setCourseTextMode(m) },
                                label = { Text(m.labelZh, maxLines = 1, softWrap = false) },
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("配色方案", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CourseColorMode.entries.forEach { c ->
                            FilterChip(
                                selected = state.prefs.colorMode == c,
                                onClick = { viewModel.setColorMode(c) },
                                label = { Text(c.labelZh, maxLines = 1, softWrap = false) },
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("课块描边", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BlockBorder.entries.forEach { b ->
                            FilterChip(
                                selected = state.prefs.blockBorder == b,
                                onClick = { viewModel.setBlockBorder(b) },
                                label = { Text(b.labelZh, maxLines = 1, softWrap = false) },
                            )
                        }
                    }
                }
            }
        }
    }
}
