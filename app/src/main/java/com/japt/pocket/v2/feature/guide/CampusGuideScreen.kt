package com.japt.pocket.v2.feature.guide

import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import com.japt.pocket.v2.core.designsystem.AppRadii
import com.japt.pocket.v2.core.designsystem.copyPlainText
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandIn
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import com.japt.pocket.v2.core.designsystem.AppIcons
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.ExpressiveSectionHeader
import com.japt.pocket.v2.core.designsystem.HyperInlineAction
import com.japt.pocket.v2.core.designsystem.MorphCopyIconButton
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.rememberCopyMorphTrigger
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.domain.schedule.ScheduleDefaults
import com.japt.pocket.v2.core.navigation.AppDestination
import kotlinx.coroutines.launch

private data class NativeGuideShortcut(
    val destination: AppDestination,
    val title: String,
    val subtitle: String,
    val icon: MorphGlyph,
    val tag: String,
)

private data class CampusContact(
    val department: String,
    val phone: String,
    val detail: String,
)

private data class GuideTip(
    val title: String,
    val summary: String,
    val body: String,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CampusGuideScreen(
    onBack: () -> Unit,
    onOpenDestination: (AppDestination) -> Unit,
) {
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val reduceMotion = rememberReduceMotion()

    val quickLinks = remember {
        listOf(
            NativeGuideShortcut(AppDestination.Notice("jyxxw_zpxx"), "招聘与实习", "校招双选会与实习公告", AppIcons.WorkOutline, "就业"),
            NativeGuideShortcut(AppDestination.Notice("jwc_bslc"), "教务办事指南", "缓考、免修与学籍流程", AppIcons.Description, "教务"),
            NativeGuideShortcut(AppDestination.Notice("xgc_jdzx"), "奖贷助学", "奖学金、助学金与资助", AppIcons.CardGiftcard, "资助"),
            NativeGuideShortcut(AppDestination.Notice("jwc_tzgg"), "教务公告", "选课、考试与教学通知", AppIcons.Campaign, "教务"),
            NativeGuideShortcut(AppDestination.Academic, "校历与选课", "官方周历、选课与学籍", AppIcons.CalendarMonth, "学业"),
            NativeGuideShortcut(AppDestination.Leave(0), "学生请假", "在线填报与审批进度", AppIcons.EventNote, "事务"),
        )
    }

    val contacts = remember {
        listOf(
            CampusContact("网络信息中心（校园网 / 认证）", "0796-8260177", "行政楼 117、119 · 工作日 8:30-12:00 / 14:00-17:30 · nic@japt.com.cn"),
            CampusContact("网络信息中心（备用专线）", "0796-8263726", "数字化与网络安全办公"),
            CampusContact("教学楼多媒体 / 现场技术支持", "0796-8263305", "4 号教学楼 E203 教学现场办公"),
            CampusContact("学院办公室（总机 / 传真）", "0796-8263529", "全校行政事务咨询"),
            CampusContact("招生热线 1", "0796-8263123", "招生咨询与入学服务"),
            CampusContact("招生热线 2", "0796-8263303", "招生咨询备用线路"),
        )
    }

    val tips = remember {
        listOf(
            GuideTip(
                title = "统一身份认证忘记密码怎么办？",
                summary = "无需跑行政楼，微信「智慧吉职」扫脸自助找回",
                body = "根据学校网络信息中心官方指引：\n" +
                    "1. 微信搜索并进入「智慧吉职」小程序；\n" +
                    "2. 使用人脸识别扫脸进入程序；\n" +
                    "3. 点击底部「我的」→「重置密码」即可自助修改统一身份认证密码。\n" +
                    "如仍无法登录，可致电网络信息中心 0796-8260177 或前往行政楼 117/119 咨询。",
            ),
            GuideTip(
                title = "校外如何访问校内 VPN 与校园网？",
                summary = "智慧门户应用系统内置 VPN 入口",
                body = "1. 校外访问内网资源：打开「智慧门户」→ 进入「应用系统」→ 找到「VPN」入口即可使用统一身份认证账号登录；\n" +
                    "2. 校园网认证：完成校园网账号与宽带账号绑定后，使用统一身份认证学号和密码认证上网，可高速访问图书馆电子资源与实训平台。",
            ),
            GuideTip(
                title = "双系统登录区别速查",
                summary = "统一认证可免密进教务，教务本地密码另行管理",
                body = "• 统一身份认证（CAS）：负责智慧门户、一卡通、图书借阅、学生请假等；新教务也支持用统一认证票据免密进入；\n" +
                    "• 本 App 登录统一认证并开启「同时连接教务」后，会用教务专用票据自动换取新教务（jwxt.japt.com.cn）会话，用于课表、成绩、空教室和校历；教务会话过期时会用统一认证自动续签，无需知道教务默认密码；\n" +
                    "• 统一认证密码与教务本地密码仍是两套凭据：单点登录不会修改教务本地密码，退出统一认证也不会清除已保存的教务登录态和课表缓存；\n" +
                    "• 统一认证已连接时，进入「登录教务系统」页面可直接点「统一认证已连接 · 免密进入教务」；只有未连接统一认证或明确知道教务本地密码时，才需要下方备用表单；\n" +
                    "• 门户或教务页右上角头像通常只有「退出登录」，没有修改教务密码的入口；如需改教务本地密码，可在教务登录页点「忘记教务密码？去教务自助找回」，或联系教务处 0796-8263150、网络信息中心 0796-8263726；\n" +
                    "• 注意：「智慧吉职」小程序扫脸后进入「我的 → 重置密码」改的是统一身份认证（智慧门户/CAS）密码，不是教务本地密码；改完可用于统一认证登录及本 App 的免密教务连接，但不能当作教务本地密码填入备用表单。",
            ),
        )
    }

    fun copyText(label: String, text: String) {
        context.copyPlainText(label, text)
        scope.launch { snackbar.showSnackbar("已复制：$text") }
    }

    fun dialPhone(phone: String) {
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone"))
        runCatching { context.startActivity(intent) }.onFailure {
            copyText("phone", phone)
        }
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        snackbarHost = { AppleCenterHudHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("吉职校园指南") },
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
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "portal_hdr") {
                ExpressiveSectionHeader(title = "校内专题直达")
            }

            val rows = quickLinks.chunked(2)
            items(rows.size, key = { "link_row_$it" }) { idx ->
                val pair = rows[idx]
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    pair.forEach { link ->
                        BentoCard(
                            modifier = Modifier.weight(1f),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            onClick = { onOpenDestination(link.destination) },
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    shape = RoundedCornerShape(AppRadii.Control),
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        MorphIcon(link.icon, contentDescription = null, size = 19.dp)
                                    }
                                }
                                Spacer(Modifier.weight(1f))
                                StatusPill(
                                    text = link.tag,
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            Text(
                                link.title,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                link.subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }

            item(key = "tips_hdr") {
                ExpressiveSectionHeader(title = "高频实用锦囊")
            }

            items(tips.size, key = { "tip_$it" }) { idx ->
                val tip = tips[idx]
                var expanded by remember { mutableStateOf(idx == 0) }
                BentoCard(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { expanded = !expanded },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(tip.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(2.dp))
                            Text(
                                tip.summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        MorphIcon(
                            icon = if (expanded) AppIcons.ExpandLess else AppIcons.ExpandMore,
                            contentDescription = null,
                        )
                    }
                    AnimatedVisibility(
                        visible = expanded,
                        enter = fadeIn(animationSpec = if (reduceMotion) snap() else AppMotion.followSpec()) +
                            expandIn(animationSpec = if (reduceMotion) snap() else AppMotion.followSpec()),
                        exit = fadeOut(animationSpec = if (reduceMotion) snap() else AppMotion.exitSpec()) +
                            shrinkOut(animationSpec = if (reduceMotion) snap() else AppMotion.exitSpec()),
                    ) {
                        Column {
                            HorizontalDivider(Modifier.padding(vertical = 10.dp))
                            Text(tip.body, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            item(key = "timetable_hdr") {
                ExpressiveSectionHeader(title = "官方作息时间速查")
            }

            item(key = "timetable_card") {
                var summer by remember { mutableStateOf(false) }
                val slots = if (summer) ScheduleDefaults.SUMMER_SLOTS else ScheduleDefaults.DEFAULT_SLOTS
                BentoCard(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MorphIcon(AppIcons.Schedule, contentDescription = null, tint = MaterialTheme.colorScheme.primary, size = 18.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (summer) "夏季作息（下午 14:30 起）" else "秋冬季作息（下午 14:00 起）",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        HyperInlineAction(
                            onClick = { summer = !summer },
                            shape = RoundedCornerShape(AppRadii.Pill),
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                            textStyle = MaterialTheme.typography.labelMedium,
                        ) {
                            Text(
                                if (summer) "切秋冬季" else "切夏季",
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    slots.forEachIndexed { idx, slot ->
                        if (idx > 0) HorizontalDivider(Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("第 ${slot.index} 节 ${slot.label}".trim(), style = MaterialTheme.typography.bodySmall)
                            Text(slot.rangeText, style = MaterialTheme.typography.bodySmall.tabular(), fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }

            item(key = "contacts_hdr") {
                ExpressiveSectionHeader(title = "校园常用电话与地点")
            }

            item(key = "address_card") {
                val addr = "江西省吉安市吉州区吉安南大道133号"
                val (addrCopied, markAddrCopied) = rememberCopyMorphTrigger()
                BentoCard(
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    onClick = {
                        copyText("address", addr)
                        markAddrCopied()
                    },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MorphIcon(AppIcons.LocationOn, contentDescription = null, active = true)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("吉安职业技术学院地址", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(addr, style = MaterialTheme.typography.bodySmall)
                        }
                        Spacer(Modifier.width(8.dp))
                        MorphIcon(
                            icon = if (addrCopied) AppIcons.Check else AppIcons.ContentCopy,
                            contentDescription = "复制地址",
                            size = 18.dp,
                        )
                    }
                }
            }

            item(key = "contacts_card") {
                BentoCard(modifier = Modifier.fillMaxWidth()) {
                    contacts.forEachIndexed { idx, contact ->
                        if (idx > 0) HorizontalDivider(Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(contact.department, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    contact.phone,
                                    style = MaterialTheme.typography.bodyMedium.tabular(),
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    contact.detail,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            MorphCopyIconButton(
                                onCopy = { copyText(contact.department, contact.phone) },
                                contentDescription = "复制号码",
                                iconSize = 18.dp,
                            )
                            IconButton(onClick = { dialPhone(contact.phone) }) {
                                MorphIcon(AppIcons.Call, contentDescription = "拨打电话", tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }
}
