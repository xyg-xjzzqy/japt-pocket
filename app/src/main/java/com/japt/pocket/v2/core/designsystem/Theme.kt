package com.japt.pocket.v2.core.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.japt.pocket.v2.data.prefs.DarkMode
import com.japt.pocket.v2.data.prefs.ThemePreset

val JaptShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(26.dp),
)

/** 全局统一留白与间距规范，确保各页面呼吸感一致。 */
object AppSpacing {
    val ScreenHorizontal = 16.dp
    val PageTop = 8.dp
    val PageBottom = 24.dp
    val SectionGap = 16.dp
    val ItemGap = 12.dp
    val SectionLabelGap = 8.dp
    val CardPadding = 16.dp
    val HeroPadding = 20.dp
}

private val BaseTypography = Typography()

val JaptTypography = Typography(
    displaySmall = BaseTypography.displaySmall.copy(
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    ),
    headlineMedium = BaseTypography.headlineMedium.copy(
        fontWeight = FontWeight.Bold,
    ),
    headlineSmall = BaseTypography.headlineSmall.copy(
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    ),
    titleLarge = BaseTypography.titleLarge.copy(
        fontWeight = FontWeight.Bold,
    ),
    titleMedium = BaseTypography.titleMedium.copy(
        fontWeight = FontWeight.SemiBold,
    ),
    titleSmall = BaseTypography.titleSmall.copy(
        fontWeight = FontWeight.SemiBold,
    ),
    labelLarge = BaseTypography.labelLarge.copy(
        fontWeight = FontWeight.Medium,
    ),
)

/** 为余额、绩点、倒计时、时间等数字开启等宽对齐（tabular figures）。 */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

@Composable
fun JaptPocketTheme(
    darkMode: DarkMode = DarkMode.SYSTEM,
    preset: ThemePreset = ThemePreset.BLUE,
    variant: SchemeVariant = SchemeVariant.TONAL_SPOT,
    content: @Composable () -> Unit,
) {
    val dark = when (darkMode) {
        DarkMode.SYSTEM -> isSystemInDarkTheme()
        DarkMode.LIGHT -> false
        DarkMode.DARK -> true
    }
    val scheme = rememberAppColorScheme(preset = preset, dark = dark, variant = variant)
    MaterialTheme(
        colorScheme = scheme,
        typography = JaptTypography,
        shapes = JaptShapes,
        content = content,
    )
}

@Composable
fun rememberAppColorScheme(
    preset: ThemePreset,
    dark: Boolean,
    variant: SchemeVariant = SchemeVariant.TONAL_SPOT,
): ColorScheme {
    val context = LocalContext.current
    return remember(preset, dark, variant) {
        val seed = preset.seedArgb
        val base = if (seed == null) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else {
            MaterialYouScheme.fromSeed(seedArgb = seed, dark = dark, variant = variant)
        }
        // 小米澎湃 OS 系统设置极净风表面层次：淡雾灰画布 + 无描边纯白大圆角卡片 + 克制澎湃蓝
        if (!dark && preset != ThemePreset.DYNAMIC) {
            val hyperBlue = if (preset == ThemePreset.BLUE) Color(0xFF2B6CF6) else base.primary
            val hyperBlueContainer = if (preset == ThemePreset.BLUE) Color(0xFFEAF1FF) else base.primaryContainer
            val hyperOnBlueContainer = if (preset == ThemePreset.BLUE) Color(0xFF1545B8) else base.onPrimaryContainer
            base.copy(
                primary = hyperBlue,
                onPrimary = Color.White,
                primaryContainer = hyperBlueContainer,
                onPrimaryContainer = hyperOnBlueContainer,
                background = Color(0xFFF4F5F8),
                surface = Color(0xFFF4F5F8),
                onSurface = Color(0xFF151821),
                onSurfaceVariant = Color(0xFF798192),
                surfaceContainerLowest = Color(0xFFFFFFFF),
                surfaceContainerLow = Color(0xFFFFFFFF),
                surfaceContainer = Color(0xFFECEEF3),
                surfaceContainerHigh = Color(0xFFE5E8F0),
                surfaceContainerHighest = Color(0xFFDDE1EC),
                outlineVariant = Color(0xFFE2E5EE),
            )
        } else if (dark && preset != ThemePreset.DYNAMIC) {
            val hyperBlueDark = if (preset == ThemePreset.BLUE) Color(0xFF4D88FF) else base.primary
            base.copy(
                primary = hyperBlueDark,
                background = Color(0xFF000000),
                surface = Color(0xFF000000),
                onSurface = Color(0xFFF2F4F8),
                onSurfaceVariant = Color(0xFF8E95A5),
                surfaceContainerLowest = Color(0xFF111216),
                surfaceContainerLow = Color(0xFF16171B),
                surfaceContainer = Color(0xFF1F2127),
                surfaceContainerHigh = Color(0xFF272A32),
                surfaceContainerHighest = Color(0xFF313540),
                outlineVariant = Color(0xFF2B2E38),
            )
        } else {
            base
        }
    }
}
