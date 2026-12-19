package com.japt.pocket.v2.feature.settings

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.japt.pocket.v2.BuildConfig
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.StatusPill
import kotlinx.coroutines.launch

private data class OpenSourceItem(
    val name: String,
    val license: String,
    val url: String,
)

private val TECH_STACK_TAGS = listOf(
    "Kotlin",
    "Jetpack Compose",
    "Material 3",
    "Hilt",
    "Navigation",
    "Coroutines",
    "OkHttp",
    "Kotlinx Serialization",
    "Room",
    "DataStore",
    "CameraX",
    "ZXing",
)

private val OPEN_SOURCE_ITEMS = listOf(
    OpenSourceItem("Kotlin", "Apache-2.0", "https://github.com/JetBrains/kotlin"),
    OpenSourceItem("Android Jetpack", "Apache-2.0", "https://developer.android.com/jetpack"),
    OpenSourceItem("Dagger Hilt", "Apache-2.0", "https://github.com/google/dagger"),
    OpenSourceItem("OkHttp", "Apache-2.0", "https://github.com/square/okhttp"),
    OpenSourceItem("MaterialKolor", "Apache-2.0", "https://github.com/jordond/MaterialKolor"),
    OpenSourceItem("ZXing", "Apache-2.0", "https://github.com/zxing/zxing"),
    OpenSourceItem("Andtun02 / school-charge-open", "MIT", "https://github.com/Andtun02/school-charge-open"),
    OpenSourceItem("zuwei522 / perfect-campus_electricity-alert", "GitHub", "https://github.com/zuwei522/perfect-campus_electricity-alert"),
    OpenSourceItem("yehu-imei / linyu", "GitHub", "https://github.com/yehu-imei/linyu"),
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AboutScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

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
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("关于", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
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
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(50.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(AppIcons.School, contentDescription = null, modifier = Modifier.size(26.dp))
                        }
                    }
                    Column {
                        Text(
                            text = "吉职口袋",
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

            // ② 技术栈
            AboutSectionLabel("技术栈")

            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TECH_STACK_TAGS.forEach { tag ->
                        StatusPill(
                            text = tag,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            // ③ 开源项目
            AboutSectionLabel("开源项目")

            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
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
                                        idx == 0 -> RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
                                        idx == OPEN_SOURCE_ITEMS.lastIndex -> RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp)
                                        else -> RoundedCornerShape(0.dp)
                                    },
                                )
                                .clickable { openUrl(item.url) }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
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
                            Icon(
                                imageVector = AppIcons.OpenInNew,
                                contentDescription = "打开主页",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                        if (idx != OPEN_SOURCE_ITEMS.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun AboutSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}
