package com.japt.pocket.v2.feature.settings

import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import com.japt.pocket.v2.core.designsystem.AppRadii
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.japt.pocket.v2.BuildConfig
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.Ios3dGradients
import com.japt.pocket.v2.core.designsystem.Ios3dIconTile
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.liquidGlassTopBar
import com.japt.pocket.v2.core.legal.FirstLaunchDisclaimerDialog
import kotlinx.coroutines.launch

private data class OpenSourceItem(
    val name: String,
    val license: String,
    val url: String,
)

private data class TechStackRow(
    val category: String,
    val stack: String,
)

private val TECH_STACK_ROWS = listOf(
    TechStackRow("语言与界面", "Kotlin · Jetpack Compose · Material 3"),
    TechStackRow("液态玻璃", "Glasmio"),
    TechStackRow("架构与网络", "Hilt · Coroutines · OkHttp"),
    TechStackRow("存储与安全", "Room · DataStore · Keystore"),
)

private val OPEN_SOURCE_ITEMS = listOf(
    OpenSourceItem("Kotlin", "Apache-2.0", "https://github.com/JetBrains/kotlin"),
    OpenSourceItem("Android Jetpack", "Apache-2.0", "https://developer.android.com/jetpack"),
    OpenSourceItem("Dagger Hilt", "Apache-2.0", "https://github.com/google/dagger"),
    OpenSourceItem("OkHttp", "Apache-2.0", "https://github.com/square/okhttp"),
    OpenSourceItem("MaterialKolor", "Apache-2.0", "https://github.com/jordond/MaterialKolor"),
    OpenSourceItem("NEORUAA / Glasmio", "Apache-2.0", "https://github.com/NEORUAA/Glasmio"),
    OpenSourceItem("ZXing", "Apache-2.0", "https://github.com/zxing/zxing"),
    OpenSourceItem("Andtun02 / school-charge-open", "MIT", "https://github.com/Andtun02/school-charge-open"),
    OpenSourceItem("zuwei522 / perfect-campus_electricity-alert", "GitHub", "https://github.com/zuwei522/perfect-campus_electricity-alert"),
    OpenSourceItem("yehu-imei / linyu", "GitHub", "https://github.com/yehu-imei/linyu"),
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AboutScreen(
    onBack: () -> Unit,
    onOpenSponsor: () -> Unit,
) {
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showDisclaimer by remember { mutableStateOf(false) }

    if (showDisclaimer) {
        FirstLaunchDisclaimerDialog(
            readOnly = true,
            onDismissReadOnly = { showDisclaimer = false },
        )
    }

    fun openUrl(url: String) {
        val ok = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.isSuccess
        if (!ok) {
            scope.launch { snackbar.showSnackbar("未找到可用浏览器打开链接") }
        }
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        snackbarHost = { AppleCenterHudHost(snackbar) },
        topBar = {
            TopAppBar(
                modifier = Modifier.liquidGlassTopBar(),
                title = { Text("关于", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    AppleGlassBackButton(onBack)
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = appScaffoldContainerColor(),
                    scrolledContainerColor = appScaffoldContainerColor(),
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(
                    start = AppSpacing.ScreenHorizontal,
                    end = AppSpacing.ScreenHorizontal,
                    top = AppSpacing.PageTop,
                    bottom = AppSpacing.PageBottom,
                ),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionGap),
        ) {
            // ① 名称与版本号
            PrecisionSurface(
                shape = MaterialTheme.shapes.large,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(AppSpacing.CardPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Ios3dIconTile(
                        systemName = "graduationcap.fill",
                        startColor = Ios3dGradients.Blue.first,
                        endColor = Ios3dGradients.Blue.second,
                        size = 48.dp,
                        iconSize = 24.dp,
                        cornerRadius = 12.dp,
                    )
                    Column {
                        Text(
                            text = "吉通",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "v${BuildConfig.VERSION_NAME} · 作者：笑一个",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // ② 赞助支持
            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                AboutSectionLabel("支持作者")

                PrecisionSurface(
                    onClick = onOpenSponsor,
                    shape = MaterialTheme.shapes.large,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(AppSpacing.CardPadding),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Ios3dIconTile(
                            systemName = "heart.fill",
                            startColor = Ios3dGradients.Blue.first,
                            endColor = Ios3dGradients.Blue.second,
                            size = 46.dp,
                            iconSize = 22.dp,
                            cornerRadius = 12.dp,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "赞助支持",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "请作者喝杯咖啡，感谢你的支持",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        MorphIcon(
                            icon = AppIcons.ChevronRight,
                            contentDescription = "查看赞助支持",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            size = 20.dp,
                        )
                    }
                }
            }

            // ②-b 法律与免责声明
            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                AboutSectionLabel("法律与声明")

                PrecisionSurface(
                    onClick = { showDisclaimer = true },
                    shape = MaterialTheme.shapes.large,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(AppSpacing.CardPadding),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Ios3dIconTile(
                            systemName = "lock.shield.fill",
                            startColor = Ios3dGradients.Blue.first,
                            endColor = Ios3dGradients.Blue.second,
                            size = 46.dp,
                            iconSize = 22.dp,
                            cornerRadius = 12.dp,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "免责声明",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "第三方开源定位、本机加密存储与使用说明",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        MorphIcon(
                            icon = AppIcons.ChevronRight,
                            contentDescription = "查看免责声明",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            size = 20.dp,
                        )
                    }
                }
            }

            // ③ 技术栈（iOS 分组键值行，告别标签胶囊堆砌）
            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                AboutSectionLabel("技术栈")

                PrecisionSurface(
                    shape = MaterialTheme.shapes.large,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        TECH_STACK_ROWS.forEachIndexed { idx, row ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = AppSpacing.CardPadding, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    text = row.category,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = row.stack,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (idx != TECH_STACK_ROWS.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = AppSpacing.CardPadding),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                                )
                            }
                        }
                    }
                }
            }

            // ④ 开源项目
            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                AboutSectionLabel("开源项目")

                PrecisionSurface(
                    shape = MaterialTheme.shapes.large,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        OPEN_SOURCE_ITEMS.forEachIndexed { idx, item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(
                                        when {
                                            OPEN_SOURCE_ITEMS.size == 1 -> MaterialTheme.shapes.large
                                            idx == 0 -> RoundedCornerShape(topStart = AppRadii.Card, topEnd = AppRadii.Card)
                                            idx == OPEN_SOURCE_ITEMS.lastIndex -> RoundedCornerShape(bottomStart = AppRadii.Card, bottomEnd = AppRadii.Card)
                                            else -> RoundedCornerShape(0.dp)
                                        },
                                    )
                                    .clickable { openUrl(item.url) }
                                    .padding(horizontal = AppSpacing.CardPadding, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = item.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f),
                                )
                                StatusPill(
                                    text = item.license,
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                MorphIcon(
                                    icon = AppIcons.OpenInNew,
                                    contentDescription = "打开主页",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    size = 17.dp,
                                )
                            }
                            if (idx != OPEN_SOURCE_ITEMS.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = AppSpacing.CardPadding),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
