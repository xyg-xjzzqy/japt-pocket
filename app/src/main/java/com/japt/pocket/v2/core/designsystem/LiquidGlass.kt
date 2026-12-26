package com.japt.pocket.v2.core.designsystem

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/** 全局界面风格状态（统一由官方 Glasmio 0.1.7 + Apple 极简体系承载）。 */
val LocalVisualStyle = staticCompositionLocalOf { VisualStyle.LIQUID_GLASS }

/** 液态玻璃材质档位：标准 Regular / 清透 Clear（供官方 Glasmio 底栏与胶囊按钮读取）。 */
val LocalGlassMaterialMode = staticCompositionLocalOf { GlassMaterialMode.REGULAR }

/** 判断当前是否启用液态玻璃模式。 */
val isLiquidGlass: Boolean
    @Composable get() = LocalVisualStyle.current == VisualStyle.LIQUID_GLASS

/** 页面级 Scaffold 容器底色：纯平 Apple 灰 #F5F5F7 / 深色 #000000，零渐变零离屏开销。 */
@Composable
fun appScaffoldContainerColor(): Color = MaterialTheme.colorScheme.background

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun appTopBarColors(): TopAppBarColors = TopAppBarDefaults.topAppBarColors(
    containerColor = appScaffoldContainerColor(),
    scrolledContainerColor = appScaffoldContainerColor(),
)

/** Apple 极简顶栏修饰符（零额外离屏层与 AGSL 着色器开销，由官方 Glasmio 按钮独立承载液态玻璃折射）。 */
fun Modifier.liquidGlassTopBar(): Modifier = this
