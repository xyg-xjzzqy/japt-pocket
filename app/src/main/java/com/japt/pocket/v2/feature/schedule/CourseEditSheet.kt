package com.japt.pocket.v2.feature.schedule

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import com.japt.pocket.v2.core.designsystem.sheetImeAndNavBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.CoursePalette
import com.japt.pocket.v2.domain.schedule.WeeksSpec

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CourseEditSheet(
    initial: Course?,
    totalWeeks: Int,
    onDismiss: () -> Unit,
    onSave: (Course) -> Unit,
    onDelete: (() -> Unit)? = null,
) {
    val initSpec = remember(initial) {
        if (initial != null) WeeksSpec.from(initial.weeks, totalWeeks) else WeeksSpec.Spec(1, totalWeeks)
    }
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var teacher by remember(initial) { mutableStateOf(initial?.teacher.orEmpty()) }
    var room by remember(initial) { mutableStateOf(initial?.room.orEmpty()) }
    var note by remember(initial) { mutableStateOf(initial?.note.orEmpty()) }
    var day by remember(initial) { mutableIntStateOf(initial?.day?.takeIf { it in 1..7 } ?: 1) }
    var startSec by remember(initial) { mutableStateOf((initial?.sections?.minOrNull() ?: 1).toString()) }
    var endSec by remember(initial) { mutableStateOf((initial?.sections?.maxOrNull() ?: 2).toString()) }
    var weekFrom by remember(initial) { mutableStateOf(initSpec.from.toString()) }
    var weekTo by remember(initial) { mutableStateOf(initSpec.to.toString()) }
    var parity by remember(initial) { mutableStateOf(initSpec.parity) }
    var colorArgb by remember(initial) { mutableIntStateOf(initial?.colorArgb ?: 0) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .sheetImeAndNavBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                if (initial == null) "添加课程" else "编辑课程",
                style = MaterialTheme.typography.titleLarge,
            )

            HyperTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("课程名称") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HyperTextField(
                    value = room,
                    onValueChange = { room = it },
                    label = { Text("教室地点") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                HyperTextField(
                    value = teacher,
                    onValueChange = { teacher = it },
                    label = { Text("任课教师") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }

            Text("星期", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(1 to "一", 2 to "二", 3 to "三", 4 to "四", 5 to "五", 6 to "六", 7 to "日").forEach { (d, lbl) ->
                    FilterChip(selected = day == d, onClick = { day = d }, label = { Text("周$lbl") })
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HyperTextField(
                    value = startSec,
                    onValueChange = { startSec = it.filter(Char::isDigit) },
                    label = { Text("开始节次") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                HyperTextField(
                    value = endSec,
                    onValueChange = { endSec = it.filter(Char::isDigit) },
                    label = { Text("结束节次") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HyperTextField(
                    value = weekFrom,
                    onValueChange = { weekFrom = it.filter(Char::isDigit) },
                    label = { Text("起始周") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                HyperTextField(
                    value = weekTo,
                    onValueChange = { weekTo = it.filter(Char::isDigit) },
                    label = { Text("结束周") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    WeeksSpec.Parity.ALL to "每周",
                    WeeksSpec.Parity.ODD to "仅单周",
                    WeeksSpec.Parity.EVEN to "仅双周",
                ).forEach { (p, lbl) ->
                    FilterChip(selected = parity == p, onClick = { parity = p }, label = { Text(lbl) })
                }
            }
            if (initSpec.exact != null) {
                Text(
                    "该课程周次为非连续周次；不改动起止周/单双周时将保留原始周次。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text("课程色块", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CoursePalette.PRESETS.forEach { argb ->
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(Color(argb))
                            .clickable { colorArgb = argb },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (colorArgb == argb) {
                            MorphIcon(AppIcons.Check, contentDescription = null, tint = Color.White, size = 18.dp)
                        }
                    }
                }
            }

            HyperTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("备注") },
                modifier = Modifier.fillMaxWidth(),
            )

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                if (onDelete != null) {
                    HyperSecondaryButton(onClick = onDelete, modifier = Modifier.weight(1f)) { Text("删除") }
                }
                Button(
                    onClick = {
                        val s1 = (startSec.toIntOrNull() ?: 1).coerceIn(1, 14)
                        val s2 = (endSec.toIntOrNull() ?: s1).coerceIn(s1, 14)
                        val w1 = (weekFrom.toIntOrNull() ?: 1).coerceIn(1, WeeksSpec.MAX_WEEK)
                        val w2 = (weekTo.toIntOrNull() ?: totalWeeks).coerceIn(w1, WeeksSpec.MAX_WEEK)
                        val weeksUnchanged = initSpec.from == w1 && initSpec.to == w2 && initSpec.parity == parity
                        val weeks = if (initial != null && weeksUnchanged) {
                            // 未改周次：保留原周次（包括无法用起止周+单双周表达的非连续集合），只做统一规范化。
                            WeeksSpec.normalize(initial.weeks)
                        } else {
                            WeeksSpec.Spec(w1, w2, parity).weeks()
                        }
                        val saved = (initial ?: Course()).copy(
                            name = name.trim(),
                            teacher = teacher.trim(),
                            room = room.trim(),
                            note = note.trim(),
                            day = day,
                            sections = (s1..s2).toList(),
                            weeks = weeks,
                            colorArgb = colorArgb,
                            source = initial?.source ?: Course.SOURCE_MANUAL,
                        )
                        onSave(saved)
                    },
                    enabled = name.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("保存")
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
