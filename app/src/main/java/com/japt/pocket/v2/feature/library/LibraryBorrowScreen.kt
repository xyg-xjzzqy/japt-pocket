package com.japt.pocket.v2.feature.library

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.data.library.LibraryActionParser
import com.japt.pocket.v2.data.library.LibActionField
import com.japt.pocket.v2.data.library.LibActionFieldType
import com.japt.pocket.v2.data.library.LibActionResult
import com.japt.pocket.v2.data.library.LibBookDetail
import com.japt.pocket.v2.data.library.LibBorrowKind
import com.japt.pocket.v2.data.library.LibBorrowPage

/** 借书易不是所有“在馆”复本都支持配送，菜单打开时先按官网实时结果说明可用性。 */
sealed interface ExpressAvailability {
    data object Checking : ExpressAvailability
    data object Unknown : ExpressAvailability
    data class Available(val page: LibBorrowPage.ExpressCopies) : ExpressAvailability
    data class Unavailable(val message: String) : ExpressAvailability
}

internal fun reservationBlockedReason(detail: LibBookDetail): String? =
    detail.availableCount.takeIf { it > 0 }?.let { count ->
        "当前有 $count 册在馆可借，需全部借出后才能预约。"
    }

internal fun expressBlockedByHoldings(detail: LibBookDetail): Boolean =
    detail.totalCopies > 0 && detail.availableCount == 0

internal fun expressMenuEnabled(
    detail: LibBookDetail,
    availability: ExpressAvailability,
): Boolean = !expressBlockedByHoldings(detail) &&
    availability !is ExpressAvailability.Checking &&
    availability !is ExpressAvailability.Unavailable

internal fun expressMenuSubtitle(
    detail: LibBookDetail,
    availability: ExpressAvailability,
): String = when {
    expressBlockedByHoldings(detail) -> "当前没有在馆可借复本，暂时无法使用借书易。"
    availability is ExpressAvailability.Checking -> "正在向图书馆确认可配送复本…"
    availability is ExpressAvailability.Unavailable -> availability.message
    availability is ExpressAvailability.Available ->
        "发现 ${availability.page.copies.size} 个可配送复本，点按选择。"
    else -> "点按后向图书馆实时确认可配送复本。"
}

/** 新建编辑快照时只从当前表单的默认值出发；旧表单或旧书的输入不会成为新表单的初始值。 */
internal fun initialBorrowFormValues(form: LibBorrowPage.Form): Map<String, String> =
    form.fields.associate { field -> field.name to field.value }

/**
 * 受控表单编辑纯函数：只有当前确实是 [LibraryBorrowUiState.Ready] 且字段属于当前表单时才更新。
 * map 始终是不可变副本，Activity 重建时由 ViewModel 持有的 borrowState 原样恢复全部编辑值。
 */
internal fun LibraryBorrowUiState.withEditedBorrowField(name: String, value: String): LibraryBorrowUiState {
    if (this !is LibraryBorrowUiState.Ready) return this
    if (form.fields.none { it.name == name }) return this
    return copy(values = values + (name to value))
}

sealed interface LibraryBorrowUiState {
    data object Closed : LibraryBorrowUiState
    data class Menu(
        val detail: LibBookDetail,
        val expressAvailability: ExpressAvailability = ExpressAvailability.Checking,
    ) : LibraryBorrowUiState
    data class Loading(
        val detail: LibBookDetail,
        val kind: LibBorrowKind? = null,
        val label: String = "正在读取图书馆页面…",
    ) : LibraryBorrowUiState

    data class Ready(
        val detail: LibBookDetail,
        val form: LibBorrowPage.Form,
        /** 编辑草稿归属当前书目的当前表单；存放于 ViewModel，不随 Composable 离开组合而丢失。 */
        val values: Map<String, String> = initialBorrowFormValues(form),
    ) : LibraryBorrowUiState
    data class Unavailable(val detail: LibBookDetail, val kind: LibBorrowKind, val message: String) : LibraryBorrowUiState
    data class ExpressCopies(val detail: LibBookDetail, val page: LibBorrowPage.ExpressCopies) : LibraryBorrowUiState
    data class Submitting(val detail: LibBookDetail, val form: LibBorrowPage.Form) : LibraryBorrowUiState
    data class ResultState(
        val detail: LibBookDetail,
        val kind: LibBorrowKind,
        val result: LibActionResult,
    ) : LibraryBorrowUiState

    data class Error(
        val detail: LibBookDetail,
        val kind: LibBorrowKind?,
        val message: String,
        val needsLogin: Boolean = false,
    ) : LibraryBorrowUiState
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryBorrowScreen(
    state: LibraryBorrowUiState,
    onClose: () -> Unit,
    onPickKind: (LibBorrowKind) -> Unit,
    onPickExpressCopy: (String) -> Unit,
    onSubmit: (LibBorrowPage.Form, Map<String, String>) -> Unit,
    onBackToMenu: () -> Unit,
    onRetry: () -> Unit,
    onOpenLogin: () -> Unit,
    onEditField: (String, String) -> Unit,
) {
    if (state is LibraryBorrowUiState.Closed) return
    val busy = state is LibraryBorrowUiState.Loading || state is LibraryBorrowUiState.Submitting
    BackHandler(enabled = state !is LibraryBorrowUiState.Menu) {
        if (!busy) onBackToMenu()
    }
    val title = when (state) {
        is LibraryBorrowUiState.Menu -> "预约 / 预借 / 借书易"
        is LibraryBorrowUiState.Loading -> state.kind?.label ?: "图书馆服务"
        is LibraryBorrowUiState.Ready -> state.form.kind.label
        is LibraryBorrowUiState.Unavailable -> state.kind.label
        is LibraryBorrowUiState.ExpressCopies -> "借书易"
        is LibraryBorrowUiState.Submitting -> state.form.kind.label
        is LibraryBorrowUiState.ResultState -> state.kind.label
        is LibraryBorrowUiState.Error -> state.kind?.label ?: "图书馆服务"
        LibraryBorrowUiState.Closed -> ""
    }
    Scaffold(
        containerColor = appScaffoldContainerColor(),
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            if (state is LibraryBorrowUiState.Menu) onClose()
                            else if (!busy) onBackToMenu()
                        },
                        enabled = !busy,
                    ) {
                        MorphIcon(AppIcons.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { padding ->
        when (state) {
            LibraryBorrowUiState.Closed -> Unit
            is LibraryBorrowUiState.Menu -> BorrowMenu(
                detail = state.detail,
                expressAvailability = state.expressAvailability,
                onPickKind = onPickKind,
                modifier = Modifier.padding(padding),
            )
            is LibraryBorrowUiState.Loading -> BorrowLoading(state.label, Modifier.padding(padding))
            is LibraryBorrowUiState.Ready -> BorrowForm(
                detail = state.detail,
                form = state.form,
                values = state.values,
                modifier = Modifier.padding(padding),
                onBack = onBackToMenu,
                onEditField = onEditField,
                onSubmit = { values -> onSubmit(state.form, values) },
            )
            is LibraryBorrowUiState.Submitting -> BorrowLoading("正在提交，请勿重复操作…", Modifier.padding(padding))
            is LibraryBorrowUiState.ExpressCopies -> ExpressCopies(
                detail = state.detail,
                page = state.page,
                modifier = Modifier.padding(padding),
                onPick = onPickExpressCopy,
                onBack = onBackToMenu,
            )
            is LibraryBorrowUiState.Unavailable -> BorrowMessage(
                detail = state.detail,
                title = "暂时不能在线${state.kind.label}",
                message = state.message,
                modifier = Modifier.padding(padding),
                primary = "重新检查" to onRetry,
                secondary = "返回重选" to onBackToMenu,
            )
            is LibraryBorrowUiState.Error -> BorrowMessage(
                detail = state.detail,
                title = "没有完成加载",
                message = state.message,
                modifier = Modifier.padding(padding),
                primary = if (state.needsLogin) "重新登录" to onOpenLogin else "重试" to onRetry,
                secondary = if (state.needsLogin) null else "返回重选" to onBackToMenu,
            )
            is LibraryBorrowUiState.ResultState -> BorrowResult(
                detail = state.detail,
                kind = state.kind,
                result = state.result,
                modifier = Modifier.padding(padding),
                onBackToMenu = onBackToMenu,
                onClose = onClose,
            )
        }
    }
}

@Composable
private fun BorrowMenu(
    detail: LibBookDetail,
    expressAvailability: ExpressAvailability,
    onPickKind: (LibBorrowKind) -> Unit,
    modifier: Modifier = Modifier,
) {
    val reservationReason = reservationBlockedReason(detail)
    val expressEnabled = expressMenuEnabled(detail, expressAvailability)
    val expressSubtitle = expressMenuSubtitle(detail, expressAvailability)
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BorrowBookHeader(detail)
        Text(
            "选择要办理的服务。页面内容由图书馆实时返回，提交前可在应用内核对。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ServiceCard(
            title = "预约借书",
            subtitle = reservationReason ?: "图书暂时全部借出时预约；到馆后按图书馆通知取书。",
            enabled = reservationReason == null,
            onClick = { onPickKind(LibBorrowKind.RESERVATION) },
        )
        ServiceCard(
            title = "预借图书",
            subtitle = "按图书馆开放的取书方式预借，具体选项以实时页面为准。",
            onClick = { onPickKind(LibBorrowKind.PRELEND) },
        )
        ServiceCard(
            title = "借书易",
            subtitle = expressSubtitle,
            enabled = expressEnabled,
            onClick = { onPickKind(LibBorrowKind.EXPRESS) },
        )
        Text(
            "提交按钮只会发送一次请求；若网络中断，应用不会自动重试，请先到“我的图书馆”核对结果。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun BorrowBookHeader(detail: LibBookDetail) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                detail.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail.author.isNotBlank()) {
                Text(
                    detail.author,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (detail.publisher.isNotBlank()) {
                Text(
                    listOf(detail.publisher, detail.pubYear).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ServiceCard(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            MorphIcon(AppIcons.MenuBook, contentDescription = null, modifier = Modifier.size(26.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (enabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (enabled) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.82f)
                    },
                )
            }
        }
    }
}

@Composable
private fun BorrowLoading(label: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            CircularProgressIndicator()
            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun BorrowForm(
    detail: LibBookDetail,
    form: LibBorrowPage.Form,
    values: Map<String, String>,
    onBack: () -> Unit,
    onEditField: (String, String) -> Unit,
    onSubmit: (Map<String, String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val visibleFields = LibraryActionParser.visibleFields(form, values)
    val missing = visibleFields.any { field -> field.required && (values[field.name] ?: field.value).isBlank() }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BorrowBookHeader(detail)
        Text(form.message, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (form.notice.isNotBlank()) {
            Text(form.notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (visibleFields.isEmpty()) {
            Text("图书馆返回的表单无需填写，核对图书信息后即可提交。", style = MaterialTheme.typography.bodyMedium)
        }
        visibleFields.forEach { field ->
            FormFieldEditor(
                field = field,
                value = values[field.name] ?: field.value,
                onChange = { onEditField(field.name, it) },
            )
        }
        Text(
            "请核对以上信息。提交后若网络中断，应用不会自动重复提交。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HyperSecondaryButton(onClick = onBack, modifier = Modifier.weight(1f)) { Text("返回重选") }
            Button(
                onClick = { onSubmit(values.toMap()) },
                enabled = !missing,
                modifier = Modifier.weight(1f),
            ) { Text("确认提交") }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun FormFieldEditor(
    field: LibActionField,
    value: String,
    onChange: (String) -> Unit,
) {
    val label = if (field.required) "${field.label} *" else field.label
    when (field.type) {
        LibActionFieldType.TEXT -> HyperTextField(
            value = value,
            onValueChange = onChange,
            label = { Text(label) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        LibActionFieldType.SELECT -> {
            var expanded by remember(field.name) { mutableStateOf(false) }
            val selected = field.options.firstOrNull { it.value == value }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Box(Modifier.fillMaxWidth()) {
                    HyperSecondaryButton(
                        onClick = { expanded = true },
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Text(
                            selected?.label ?: "请选择",
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        field.options.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option.label) },
                                onClick = {
                                    expanded = false
                                    onChange(option.value)
                                },
                            )
                        }
                    }
                }
            }
        }
        LibActionFieldType.CHOICE -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            field.options.forEach { option ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onChange(option.value) }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = value == option.value, onClick = { onChange(option.value) })
                    Text(option.label, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun ExpressCopies(
    detail: LibBookDetail,
    page: LibBorrowPage.ExpressCopies,
    onPick: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var pendingBarcode by remember(page) { mutableStateOf<String?>(null) }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BorrowBookHeader(detail)
        Text(page.message, style = MaterialTheme.typography.bodyMedium)
        page.copies.forEach { copy ->
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("可借复本", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(copy.barcode, style = MaterialTheme.typography.bodyMedium)
                        if (copy.status.isNotBlank()) {
                            Text(copy.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Button(onClick = { pendingBarcode = copy.barcode }) { Text("选择") }
                }
            }
        }
        HyperSecondaryButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("返回重选") }
    }
    pendingBarcode?.let { barcode ->
        AlertDialog(
            onDismissRequest = { pendingBarcode = null },
            title = { Text("加入借书车？") },
            text = {
                Text("将把复本 $barcode 加入官方借书车。下一步可在应用内核对信息，再决定是否提交借阅。")
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingBarcode = null
                    onPick(barcode)
                }) { Text("继续") }
            },
            dismissButton = {
                TextButton(onClick = { pendingBarcode = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun BorrowMessage(
    detail: LibBookDetail,
    title: String,
    message: String,
    primary: Pair<String, () -> Unit>,
    secondary: Pair<String, () -> Unit>?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        BorrowBookHeader(detail)
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MorphIcon(AppIcons.Info, contentDescription = null, modifier = Modifier.size(28.dp))
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (secondary != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HyperSecondaryButton(
                    onClick = secondary.second,
                    modifier = Modifier.weight(1f),
                ) { Text(secondary.first, maxLines = 1, softWrap = false) }
                Button(
                    onClick = primary.second,
                    modifier = Modifier.weight(1f),
                ) { Text(primary.first, maxLines = 1, softWrap = false) }
            }
        } else {
            Button(onClick = primary.second, modifier = Modifier.fillMaxWidth()) { Text(primary.first) }
        }
    }
}

@Composable
private fun BorrowResult(
    detail: LibBookDetail,
    kind: LibBorrowKind,
    result: LibActionResult,
    onBackToMenu: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val title = when (result) {
        is LibActionResult.Success -> "${kind.label}已提交"
        is LibActionResult.Rejected -> "图书馆未接受本次${kind.label}"
        is LibActionResult.Pending -> "需要核对办理结果"
    }
    val message = when (result) {
        is LibActionResult.Success -> result.message
        is LibActionResult.Rejected -> result.message
        is LibActionResult.Pending -> result.message
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        BorrowBookHeader(detail)
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MorphIcon(
                    if (result is LibActionResult.Success) AppIcons.Check else AppIcons.Info,
                    contentDescription = null,
                    modifier = Modifier.size(30.dp),
                )
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(message, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HyperSecondaryButton(
                onClick = onBackToMenu,
                modifier = Modifier.weight(1f),
            ) { Text("继续办理", maxLines = 1, softWrap = false) }
            Button(
                onClick = onClose,
                modifier = Modifier.weight(1f),
            ) { Text("完成", maxLines = 1, softWrap = false) }
        }
    }
}
