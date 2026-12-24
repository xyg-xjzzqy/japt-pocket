package com.japt.pocket.v2.feature.room

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun ClassroomBookingDialog(
    state: RoomUiState,
    onDismiss: () -> Unit,
    onSubmit: (reason: String, audience: String) -> Unit,
) {
    val room = state.bookingRoom ?: return
    // 账号代次也参与 key：换号后即使又打开同名教室，也不能恢复上一个账号填写的理由/参加对象。
    var reason by rememberSaveable(room.id, room.name, state.bookingSnapshot?.ownerEpoch) { mutableStateOf("") }
    var audience by rememberSaveable(room.id, room.name, state.bookingSnapshot?.ownerEpoch) { mutableStateOf("") }
    val success = state.bookingSuccess
    val outcomeUnknown = state.bookingOutcomeUnknown
    val busy = state.bookingLoading || state.bookingSubmitting
    AlertDialog(
        onDismissRequest = { if (!state.bookingSubmitting) onDismiss() },
        title = {
            Text(
                when {
                    success != null -> "预约申请已提交"
                    outcomeUnknown -> "预约结果待确认"
                    else -> "预约 · ${room.name}"
                },
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 430.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when {
                    success != null -> {
                        Text(success, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "最终结果以学校审批为准，可在教务系统场地预约记录中查看进度。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    outcomeUnknown -> {
                        Text(
                            state.bookingError ?: "学校尚未返回可确认的预约回执，申请可能已被受理。请先到教务系统预约记录中核实，切勿重复提交。",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            "本次提交结果尚未确认，已禁止在当前弹窗重复提交。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    state.bookingLoading -> {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                        Text("正在读取校历、校区和申请人信息…", style = MaterialTheme.typography.bodyMedium)
                    }
                    state.bookingContext == null || state.bookingSnapshot == null -> {
                        Text(
                            state.bookingError ?: "暂时无法读取预约信息，请返回后重试。",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    else -> {
                        // 上一个分支已覆盖 context/snapshot 任一为空；这里二者是同一原子状态快照。
                        val snapshot = requireNotNull(state.bookingSnapshot)
                        val day = listOf("", "周一", "周二", "周三", "周四", "周五", "周六", "周日")
                            .getOrElse(snapshot.dayOfWeek) { "" }
                        val sections = formatRoomSections(snapshot.sections.toSet())
                        Text(
                            "第${snapshot.week}周 $day $sections · ${snapshot.context.xnm} 学年",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            "提交的是预约申请，是否通过由学校审批。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        HyperTextField(
                            value = reason,
                            onValueChange = { if (it.length <= 200) reason = it },
                            label = { Text("借用理由（建议填写）") },
                            placeholder = { Text("例如：班级主题班会 / 竞赛备赛") },
                            supportingText = { Text("${reason.length}/200") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        HyperTextField(
                            value = audience,
                            onValueChange = { if (it.length <= 200) audience = it },
                            label = { Text("参加对象（选填）") },
                            placeholder = { Text("例如：本班同学 30 人") },
                            supportingText = { Text("${audience.length}/200") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (!state.bookingError.isNullOrBlank()) {
                            Text(state.bookingError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                success != null -> TextButton(onClick = onDismiss) { Text("完成") }
                outcomeUnknown -> TextButton(onClick = onDismiss) { Text("关闭") }
                !state.bookingSubmitting && state.bookingContext != null && state.bookingSnapshot != null -> TextButton(
                    onClick = { onSubmit(reason, audience) },
                    enabled = true,
                ) { Text(if (state.bookingSubmitting) "提交中…" else "确认预约") }
            }
        },
        dismissButton = {
            if (success == null && !outcomeUnknown) {
                TextButton(onClick = onDismiss, enabled = !state.bookingSubmitting) { Text("取消") }
            }
        },
    )
}
