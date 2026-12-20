package com.japt.pocket.v2.feature.logistics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.rememberCopyMorphTrigger
import com.japt.pocket.v2.data.logistics.CreateRepairRequest
import com.japt.pocket.v2.data.logistics.CreateSecondHandRequest
import com.japt.pocket.v2.data.logistics.GuestbookPost
import com.japt.pocket.v2.data.logistics.LogisticsAttrNode
import com.japt.pocket.v2.data.logistics.LogisticsMemberProfile
import com.japt.pocket.v2.data.logistics.RepairOrder
import com.japt.pocket.v2.data.logistics.RepairSubItem
import com.japt.pocket.v2.data.logistics.SecondHandComment
import com.japt.pocket.v2.data.logistics.SecondHandItem
import com.japt.pocket.v2.data.logistics.TradingCategory
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun CreateRepairSheet(
    attrTree: List<LogisticsAttrNode>,
    profile: LogisticsMemberProfile?,
    submitting: Boolean,
    uploadingPhoto: Boolean,
    onUploadPhoto: (Context, Uri, (String) -> Unit) -> Unit,
    onSubmit: (CreateRepairRequest) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var bxType by remember { mutableStateOf("2000") }

    val locRoot = remember(attrTree, bxType) {
        val targetId = if (bxType == "3000") "4000" else "1000"
        attrTree.firstOrNull { it.id == targetId }?.children.orEmpty()
    }
    val itemRoot = remember(attrTree) {
        attrTree.firstOrNull { it.id == "2000" }?.children.orEmpty()
    }

    var selSchool by remember(locRoot) { mutableStateOf(locRoot.firstOrNull()) }
    var selCampus by remember(selSchool) { mutableStateOf(selSchool?.children?.firstOrNull()) }
    var selBuilding by remember(selCampus) { mutableStateOf(selCampus?.children?.firstOrNull()) }

    var selProj1 by remember(itemRoot) { mutableStateOf(itemRoot.firstOrNull()) }
    var selProj2 by remember(selProj1) { mutableStateOf(selProj1?.children?.firstOrNull()) }
    var selProj3 by remember(selProj2) { mutableStateOf(selProj2?.children?.firstOrNull()) }
    val selectedItems = remember { mutableStateListOf<RepairSubItem>() }

    var netOrderType by remember { mutableStateOf("30001001") }
    var netOperatorId by remember { mutableStateOf("10000") }
    var needModem by remember { mutableStateOf("0") }
    var expectedTime by remember { mutableStateOf("${LocalDate.now()} 14:00至18:00") }

    var address by remember { mutableStateOf("") }
    var remarks by remember { mutableStateOf("") }
    var linkman by remember(profile) { mutableStateOf(profile?.username.orEmpty()) }
    var mobile by remember(profile) { mutableStateOf(profile?.mobile.orEmpty()) }
    val photoPaths = remember { mutableStateListOf<String>() }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && photoPaths.size < 3) {
            onUploadPhoto(context, uri) { path -> photoPaths += path }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("发起报修工单", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = bxType == "2000",
                    onClick = { bxType = "2000" },
                    label = { Text("后勤报修") },
                )
                FilterChip(
                    selected = bxType == "3000",
                    onClick = { bxType = "3000" },
                    label = { Text("宿舍宽带服务") },
                )
            }

            if (locRoot.isNotEmpty()) {
                AttrSelectorRow("所属校区 / 区域", locRoot, selSchool) { selSchool = it }
                val level2 = selSchool?.children.orEmpty()
                if (level2.isNotEmpty()) {
                    AttrSelectorRow(if (bxType == "3000") "所在楼栋" else "报修区域", level2, selCampus) { selCampus = it }
                }
                val level3 = selCampus?.children.orEmpty()
                if (level3.isNotEmpty()) {
                    AttrSelectorRow("楼栋 / 位置", level3, selBuilding) { selBuilding = it }
                }
            }

            OutlinedTextField(
                value = address,
                onValueChange = { address = it },
                label = { Text(if (bxType == "3000") "宿舍房号 *" else "详细地址 / 房号") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            if (bxType == "2000") {
                if (itemRoot.isNotEmpty()) {
                    AttrSelectorRow("故障大类", itemRoot, selProj1) { selProj1 = it }
                    val p2 = selProj1?.children.orEmpty()
                    if (p2.isNotEmpty()) {
                        AttrSelectorRow("故障分类", p2, selProj2) { selProj2 = it }
                    }
                    val p3 = selProj2?.children.orEmpty()
                    if (p3.isNotEmpty()) {
                        AttrSelectorRow("具体故障", p3, selProj3) { selProj3 = it }
                    }
                    OutlinedButton(
                        onClick = {
                            val p1Node = selProj1 ?: return@OutlinedButton
                            selectedItems += RepairSubItem(
                                pid1 = p1Node.id,
                                pid2 = selProj2?.id.orEmpty(),
                                pid3 = selProj3?.id.orEmpty(),
                                pname1 = p1Node.name,
                                pname2 = selProj2?.name.orEmpty(),
                                pname3 = selProj3?.name.orEmpty(),
                            )
                        },
                    ) {
                        MorphIcon(AppIcons.Add, contentDescription = null, size = 16.dp)
                        Spacer(Modifier.width(4.dp))
                        Text("添加到报修项目清单")
                    }
                }
                if (selectedItems.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        selectedItems.forEachIndexed { idx, item ->
                            InputChip(
                                selected = true,
                                onClick = { selectedItems.removeAt(idx) },
                                label = { Text(item.displayLabel()) },
                                trailingIcon = {
                                    MorphIcon(AppIcons.Close, contentDescription = "移除", size = 16.dp)
                                },
                            )
                        }
                    }
                }
            } else {
                Text("宽带业务类型", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf("30001001" to "宽带报修/迁移", "30001002" to "宽带新装", "30001003" to "宽带续费").forEach { (id, lbl) ->
                        FilterChip(selected = netOrderType == id, onClick = { netOrderType = id }, label = { Text(lbl) })
                    }
                }
                Text("运营商", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("10000" to "电信", "10010" to "联通", "10086" to "移动").forEach { (id, lbl) ->
                        FilterChip(selected = netOperatorId == id, onClick = { netOperatorId = id }, label = { Text(lbl) })
                    }
                }
                if (netOrderType == "30001002") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = needModem == "0", onClick = { needModem = "0" }, label = { Text("不需要光猫") })
                        FilterChip(selected = needModem == "1", onClick = { needModem = "1" }, label = { Text("需要光猫") })
                    }
                }
                OutlinedTextField(
                    value = expectedTime,
                    onValueChange = { expectedTime = it },
                    label = { Text("预约上门时间 *") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            OutlinedTextField(
                value = remarks,
                onValueChange = { remarks = it },
                label = { Text("故障补充说明") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = linkman,
                    onValueChange = { linkman = it },
                    label = { Text("联系人 *") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = mobile,
                    onValueChange = { mobile = it },
                    label = { Text("联系电话 *") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.weight(1.2f),
                )
            }

            PhotoUploadRow(
                photoCount = photoPaths.size,
                maxCount = 3,
                uploading = uploadingPhoto,
                onPick = {
                    photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                onClear = { photoPaths.clear() },
            )

            val canSubmit = linkman.isNotBlank() && mobile.isNotBlank() && !submitting && !uploadingPhoto &&
                (if (bxType == "2000") (selectedItems.isNotEmpty() || selProj1 != null) else address.isNotBlank())

            Button(
                enabled = canSubmit,
                onClick = {
                    val itemsToSend = if (bxType == "2000") {
                        selectedItems.toList().ifEmpty {
                            listOfNotNull(
                                selProj1?.let {
                                    RepairSubItem(
                                        pid1 = it.id,
                                        pid2 = selProj2?.id.orEmpty(),
                                        pid3 = selProj3?.id.orEmpty(),
                                        pname1 = it.name,
                                        pname2 = selProj2?.name.orEmpty(),
                                        pname3 = selProj3?.name.orEmpty(),
                                    )
                                },
                            )
                        }
                    } else {
                        val name = when (netOrderType) {
                            "30001002" -> "宽带新装"
                            "30001003" -> "宽带续费"
                            else -> "宽带报修（迁移）"
                        }
                        listOf(RepairSubItem(pid1 = netOrderType, pname1 = name))
                    }
                    onSubmit(
                        CreateRepairRequest(
                            bxType = bxType,
                            schoolId = selSchool?.id.orEmpty(),
                            schoolName = selSchool?.name.orEmpty(),
                            campusId = selCampus?.id.orEmpty(),
                            campusName = selCampus?.name.orEmpty(),
                            subCampusId = selBuilding?.id.orEmpty(),
                            subCampusName = selBuilding?.name.orEmpty(),
                            address = address.trim(),
                            remarks = remarks.trim(),
                            linkman = linkman.trim(),
                            mobile = mobile.trim(),
                            items = itemsToSend,
                            photoPaths = photoPaths.toList(),
                            netOrderType = netOrderType,
                            netOperatorId = netOperatorId,
                            needModem = needModem,
                            expectedTime = expectedTime.trim(),
                        ),
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (submitting) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text("提交报修工单")
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun AttrSelectorRow(
    label: String,
    options: List<LogisticsAttrNode>,
    selected: LogisticsAttrNode?,
    onSelect: (LogisticsAttrNode) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { node ->
                FilterChip(
                    selected = selected?.id == node.id,
                    onClick = { onSelect(node) },
                    label = { Text(node.name) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CreateGuestbookSheet(
    submitting: Boolean,
    uploadingPhoto: Boolean,
    onUploadPhoto: (Context, Uri, (String) -> Unit) -> Unit,
    onSubmit: (String, String, List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var type by remember { mutableStateOf("留言") }
    var msg by remember { mutableStateOf("") }
    val photoPaths = remember { mutableStateListOf<String>() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && photoPaths.size < 3) onUploadPhoto(context, uri) { photoPaths += it }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("发表意见通留言", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("留言", "投诉", "建议", "求助").forEach { t ->
                    FilterChip(selected = type == t, onClick = { type = t }, label = { Text(t) })
                }
            }
            OutlinedTextField(
                value = msg,
                onValueChange = { msg = it },
                label = { Text("留言内容 *") },
                placeholder = { Text("请输入具体情况、建议或求助内容") },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
            )
            PhotoUploadRow(
                photoCount = photoPaths.size,
                maxCount = 3,
                uploading = uploadingPhoto,
                onPick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                onClear = { photoPaths.clear() },
            )
            Button(
                enabled = msg.isNotBlank() && !submitting && !uploadingPhoto,
                onClick = { onSubmit(type, msg, photoPaths.toList()) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("立即发布")
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GuestbookDetailSheet(
    post: GuestbookPost,
    loading: Boolean,
    submitting: Boolean,
    onReply: (String, () -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var replyText by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusPill(
                    text = post.type,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Text(
                    text = "${post.uname} · ${post.timeText}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(text = post.msg, style = MaterialTheme.typography.bodyLarge)
            if (post.school.isNotBlank()) {
                Text(
                    text = post.school,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            HorizontalDivider()
            Text(
                text = "全部回复（${post.replies.size}）",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            if (loading) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            } else if (post.replies.isEmpty()) {
                Text(
                    text = "暂无回复，来发表第一条回复吧",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                post.replies.forEach { rep ->
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "${rep.uname.ifBlank { rep.type }} · ${rep.timeText}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(text = rep.msg, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedTextField(
                    value = replyText,
                    onValueChange = { replyText = it },
                    placeholder = { Text("输入回复内容…") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    enabled = replyText.isNotBlank() && !submitting,
                    onClick = { onReply(replyText) { replyText = "" } },
                ) {
                    Text("回复")
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CreateLostFoundSheet(
    initialTypeId: String,
    profile: LogisticsMemberProfile?,
    submitting: Boolean,
    uploadingPhoto: Boolean,
    onUploadPhoto: (Context, Uri, (String) -> Unit) -> Unit,
    onSubmit: (String, String, String, String, String, List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var typeId by remember { mutableStateOf(initialTypeId) }
    var msg by remember { mutableStateOf("") }
    var linkman by remember(profile) { mutableStateOf(profile?.username.orEmpty()) }
    var tel by remember(profile) { mutableStateOf(profile?.mobile.orEmpty()) }
    var address by remember(profile) { mutableStateOf(profile?.school.orEmpty()) }
    val photoPaths = remember { mutableStateListOf<String>() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && photoPaths.size < 3) onUploadPhoto(context, uri) { photoPaths += it }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("发布失物招领", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = typeId == "1", onClick = { typeId = "1" }, label = { Text("招领启事") })
                FilterChip(selected = typeId == "2", onClick = { typeId = "2" }, label = { Text("寻物启事") })
            }
            OutlinedTextField(
                value = msg,
                onValueChange = { msg = it },
                label = { Text("物品描述、时间与地点 *") },
                minLines = 3,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = linkman,
                    onValueChange = { linkman = it },
                    label = { Text("联系人 *") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = tel,
                    onValueChange = { tel = it },
                    label = { Text("联系电话 *") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.weight(1.2f),
                )
            }
            OutlinedTextField(
                value = address,
                onValueChange = { address = it },
                label = { Text("地址 / 校区") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            PhotoUploadRow(
                photoCount = photoPaths.size,
                maxCount = 3,
                uploading = uploadingPhoto,
                onPick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                onClear = { photoPaths.clear() },
            )
            Button(
                enabled = msg.isNotBlank() && linkman.isNotBlank() && tel.isNotBlank() && !submitting && !uploadingPhoto,
                onClick = { onSubmit(typeId, msg, linkman, tel, address, photoPaths.toList()) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("立即发布")
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CreateSecondHandSheet(
    profile: LogisticsMemberProfile?,
    submitting: Boolean,
    uploadingPhoto: Boolean,
    onUploadPhoto: (Context, Uri, (String) -> Unit) -> Unit,
    onSubmit: (CreateSecondHandRequest) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var commType by remember { mutableStateOf("qita") }
    var degree by remember { mutableStateOf("95成新") }
    var tradingWay by remember { mutableStateOf("当面交易") }
    var price by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("") }
    var linkman by remember(profile) { mutableStateOf(profile?.username.orEmpty()) }
    var mobile by remember(profile) { mutableStateOf(profile?.mobile.orEmpty()) }
    var wxqq by remember { mutableStateOf("") }
    val photoPaths = remember { mutableStateListOf<String>() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && photoPaths.size < 6) onUploadPhoto(context, uri) { photoPaths += it }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("发布二手宝贝", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TradingCategory.publishable.forEach { cat ->
                    FilterChip(selected = commType == cat.code, onClick = { commType = cat.code }, label = { Text(cat.label) })
                }
            }
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf("全新", "95成新", "9成新", "8成新", "7成新").forEach { d ->
                    FilterChip(selected = degree == d, onClick = { degree = d }, label = { Text(d) })
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("当面交易", "淘宝交易", "其它方式").forEach { w ->
                    FilterChip(selected = tradingWay == w, onClick = { tradingWay = w }, label = { Text(w) })
                }
            }
            OutlinedTextField(
                value = price,
                onValueChange = { price = it.filter { ch -> ch.isDigit() || ch == '.' } },
                label = { Text("转让价格（元）*") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = content,
                onValueChange = { content = it },
                label = { Text("宝贝详细描述 *") },
                minLines = 3,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = linkman,
                    onValueChange = { linkman = it },
                    label = { Text("联系人 *") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = mobile,
                    onValueChange = { mobile = it },
                    label = { Text("联系电话 *") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.weight(1.2f),
                )
            }
            OutlinedTextField(
                value = wxqq,
                onValueChange = { wxqq = it },
                label = { Text("微信 / QQ（选填）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            PhotoUploadRow(
                photoCount = photoPaths.size,
                maxCount = 6,
                uploading = uploadingPhoto,
                onPick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                onClear = { photoPaths.clear() },
            )
            Button(
                enabled = price.isNotBlank() && content.isNotBlank() && linkman.isNotBlank() && mobile.isNotBlank() && !submitting && !uploadingPhoto,
                onClick = {
                    onSubmit(
                        CreateSecondHandRequest(
                            commType = commType,
                            degree = degree,
                            tradingWay = tradingWay,
                            price = price,
                            content = content,
                            linkman = linkman,
                            mobile = mobile,
                            wxqq = wxqq,
                            photoPaths = photoPaths.toList(),
                        ),
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("发布宝贝信息")
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SecondHandDetailSheet(
    item: SecondHandItem,
    comments: List<SecondHandComment>,
    loading: Boolean,
    submitting: Boolean,
    onComment: (String, () -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var msgText by remember { mutableStateOf("") }

    fun copyText(label: String, value: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(context, "已复制$label", Toast.LENGTH_SHORT).show()
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusPill(
                    text = item.categoryLabel,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                if (item.degree.isNotBlank()) {
                    Text(item.degree, style = MaterialTheme.typography.labelMedium)
                }
                Spacer(Modifier.weight(1f))
                if (item.price.isNotBlank()) {
                    Text(
                        text = "¥${item.price}",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Text(text = item.content, style = MaterialTheme.typography.bodyLarge)
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("卖家：${item.linkman}  ·  ${item.tradingWay.ifBlank { "当面交易" }}", style = MaterialTheme.typography.bodySmall)
                    if (item.school.isNotBlank()) {
                        Text("校区：${item.school}", style = MaterialTheme.typography.bodySmall)
                    }
                    if (item.createDate.isNotBlank()) {
                        Text("发布：${item.createDate}（${item.validDays}天有效）", style = MaterialTheme.typography.bodySmall)
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (item.mobile.isNotBlank()) {
                            val (phoneCopied, markPhoneCopied) = rememberCopyMorphTrigger()
                            AssistChip(
                                onClick = {
                                    copyText("手机号", item.mobile)
                                    markPhoneCopied()
                                },
                                label = { Text("复制电话 ${item.mobile}") },
                                leadingIcon = {
                                    MorphIcon(
                                        icon = if (phoneCopied) AppIcons.Check else AppIcons.ContentCopy,
                                        contentDescription = null,
                                        size = 16.dp,
                                    )
                                },
                            )
                        }
                        if (item.wxqq.isNotBlank()) {
                            AssistChip(
                                onClick = { copyText("微信/QQ", item.wxqq) },
                                label = { Text("微信/QQ ${item.wxqq}") },
                            )
                        }
                    }
                }
            }
            HorizontalDivider()
            Text("全部留言（${comments.size}）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            if (loading) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            } else if (comments.isEmpty()) {
                Text("暂无留言", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                comments.forEach { c ->
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("${c.username} · ${c.createTime}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            Text(c.message, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedTextField(
                    value = msgText,
                    onValueChange = { msgText = it },
                    placeholder = { Text("询问细节或约看…") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    enabled = msgText.isNotBlank() && !submitting,
                    onClick = { onComment(msgText) { msgText = "" } },
                ) {
                    Text("发送")
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
internal fun RateRepairDialog(
    order: RepairOrder,
    submitting: Boolean,
    onSubmit: (Int, Boolean, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var star by remember { mutableIntStateOf(5) }
    var repaired by remember { mutableStateOf(true) }
    var review by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("评价本次维修") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("工单号 ${order.id}", style = MaterialTheme.typography.labelSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (1..5).forEach { s ->
                        FilterChip(
                            selected = star == s,
                            onClick = { star = s },
                            label = { Text("${s}星") },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = repaired, onClick = { repaired = true }, label = { Text("已修好") })
                    FilterChip(selected = !repaired, onClick = { repaired = false }, label = { Text("未修好") })
                }
                OutlinedTextField(
                    value = review,
                    onValueChange = { review = it },
                    placeholder = { Text("评价内容（选填）") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !submitting,
                onClick = { onSubmit(star, repaired, review) },
            ) { Text("提交评价") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun PhotoUploadRow(
    photoCount: Int,
    maxCount: Int,
    uploading: Boolean,
    onPick: () -> Unit,
    onClear: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedButton(
            enabled = !uploading && photoCount < maxCount,
            onClick = onPick,
        ) {
            if (uploading) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(6.dp))
                Text("上传中…")
            } else {
                MorphIcon(AppIcons.PhotoLibrary, contentDescription = null, size = 16.dp)
                Spacer(Modifier.width(6.dp))
                Text("上传图片 ($photoCount/$maxCount)")
            }
        }
        if (photoCount > 0) {
            TextButton(onClick = onClear) { Text("清空") }
        }
    }
}
