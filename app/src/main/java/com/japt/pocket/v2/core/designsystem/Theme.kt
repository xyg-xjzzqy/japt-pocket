package com.japt.pocket.v2.core.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.japt.pocket.v2.data.prefs.DarkMode
import com.japt.pocket.v2.data.prefs.ThemePreset

/**
 * KernelSU 管理器 Miuix 风格设计令牌（基于 Material 3）：
 * 浅灰画布（#F7F7F7）/ 纯黑 OLED 深色（#000000）+ 无描边无阴影纯白大圆角卡片 + 柔和 Miuix 蓝（#3482FF）。
 */
object MiuixColors {
    val Blue = Color(0xFF3482FF)
    val BlueDarkMode = Color(0xFF458EFF)
    val HeroBlueBg = Color(0xFFE8F1FF)
    val HeroBlueFg = Color(0xFF1449A8)
    val HeroBlueBgDark = Color(0xFF16243A)
    val HeroBlueFgDark = Color(0xFFD6E7FF)

    val CanvasLight = Color(0xFFF7F7F7)
    val CardLight = Color(0xFFFFFFFF)
    val InputLight = Color(0xFFF2F3F5)
    val SurfaceHighLight = Color(0xFFEAECEF)
    val TextPrimaryLight = Color(0xFF1A1C1E)
    val TextMutedLight = Color(0xFF767B84)
    val DividerLight = Color(0xFFE8EAEE)

    val Green = Color(0xFF16A34A)
    val GreenBgLight = Color(0xFFEAF9F0)
    val GreenFgLight = Color(0xFF15803D)
    val GreenDark = Color(0xFF34D399)
    val GreenBgDark = Color(0xFF122D21)
    val GreenFgDark = Color(0xFF86EFAC)

    val ErrorLight = Color(0xFFEF4444)
    val ErrorBgLight = Color(0xFFFDECEC)
    val ErrorFgLight = Color(0xFFB91C1C)
    val ErrorDark = Color(0xFFF87171)
    val ErrorBgDark = Color(0xFF3A181A)
    val ErrorFgDark = Color(0xFFFECACA)

    val CanvasDark = Color(0xFF000000)
    val CardDark = Color(0xFF1C1C1E)
    val InputDark = Color(0xFF262629)
    val SurfaceHighDark = Color(0xFF2E2E32)
    val TextPrimaryDark = Color(0xFFF2F2F5)
    val TextMutedDark = Color(0xFF8E8E93)
    val DividerDark = Color(0xFF2C2C2F)
}

/** Miuix 大圆角规范：卡片 18dp、顶部 Hero 卡片 20dp、按钮与输入框 12dp。 */
val JaptShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(20.dp),
)

/** 全局统一留白与间距规范：留白充足、呼吸感一致。 */
object AppSpacing {
    val ScreenHorizontal = 16.dp
    val PageTop = 10.dp
    val PageBottom = 28.dp
    val SectionGap = 16.dp
    val ItemGap = 12.dp
    val SectionLabelGap = 8.dp
    val CardPadding = 18.dp
    val HeroPadding = 20.dp
    val CardRadius = 18.dp
    val HeroRadius = 20.dp
    val ButtonRadius = 12.dp
    val InputRadius = 12.dp
}

private val BaseTypography = Typography()

val JaptTypography = Typography(
    displaySmall = BaseTypography.displaySmall.copy(
        fontSize = 32.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.5).sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    ),
    headlineMedium = BaseTypography.headlineMedium.copy(
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.4).sp,
        fontWeight = FontWeight.Bold,
    ),
    headlineSmall = BaseTypography.headlineSmall.copy(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
    ),
    titleLarge = BaseTypography.titleLarge.copy(
        fontSize = 20.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.2).sp,
        fontWeight = FontWeight.Bold,
    ),
    titleMedium = BaseTypography.titleMedium.copy(
        fontSize = 16.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleSmall = BaseTypography.titleSmall.copy(
        fontSize = 15.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = BaseTypography.bodyLarge.copy(
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodyMedium = BaseTypography.bodyMedium.copy(
        fontSize = 14.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodySmall = BaseTypography.bodySmall.copy(
        fontSize = 13.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelLarge = BaseTypography.labelLarge.copy(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelMedium = BaseTypography.labelMedium.copy(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelSmall = BaseTypography.labelSmall.copy(
        fontSize = 11.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.Medium,
    ),
)

/** 为余额、绩点、倒计时、时间等数字开启等宽对齐（tabular figures）。 */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

private val MiuixLightColorScheme = lightColorScheme(
    primary = MiuixColors.Blue,
    onPrimary = Color.White,
    primaryContainer = MiuixColors.HeroBlueBg,
    onPrimaryContainer = MiuixColors.HeroBlueFg,
    secondary = MiuixColors.Blue,
    onSecondary = Color.White,
    secondaryContainer = MiuixColors.HeroBlueBg,
    onSecondaryContainer = MiuixColors.HeroBlueFg,
    tertiary = MiuixColors.Green,
    onTertiary = Color.White,
    tertiaryContainer = MiuixColors.GreenBgLight,
    onTertiaryContainer = MiuixColors.GreenFgLight,
    background = MiuixColors.CanvasLight,
    onBackground = MiuixColors.TextPrimaryLight,
    surface = MiuixColors.CanvasLight,
    onSurface = MiuixColors.TextPrimaryLight,
    surfaceVariant = MiuixColors.InputLight,
    onSurfaceVariant = MiuixColors.TextMutedLight,
    surfaceContainerLowest = MiuixColors.CardLight,
    surfaceContainerLow = MiuixColors.CardLight,
    surfaceContainer = MiuixColors.InputLight,
    surfaceContainerHigh = MiuixColors.SurfaceHighLight,
    surfaceContainerHighest = MiuixColors.InputLight,
    outline = Color(0xFFD6DAE2),
    outlineVariant = MiuixColors.DividerLight,
    error = MiuixColors.ErrorLight,
    onError = Color.White,
    errorContainer = MiuixColors.ErrorBgLight,
    onErrorContainer = MiuixColors.ErrorFgLight,
)

private val MiuixDarkColorScheme = darkColorScheme(
    primary = MiuixColors.BlueDarkMode,
    onPrimary = Color.White,
    primaryContainer = MiuixColors.HeroBlueBgDark,
    onPrimaryContainer = MiuixColors.HeroBlueFgDark,
    secondary = MiuixColors.BlueDarkMode,
    onSecondary = Color.White,
    secondaryContainer = MiuixColors.HeroBlueBgDark,
    onSecondaryContainer = MiuixColors.HeroBlueFgDark,
    tertiary = MiuixColors.GreenDark,
    onTertiary = Color(0xFF042214),
    tertiaryContainer = MiuixColors.GreenBgDark,
    onTertiaryContainer = MiuixColors.GreenFgDark,
    background = MiuixColors.CanvasDark,
    onBackground = MiuixColors.TextPrimaryDark,
    surface = MiuixColors.CanvasDark,
    onSurface = MiuixColors.TextPrimaryDark,
    surfaceVariant = MiuixColors.CardDark,
    onSurfaceVariant = MiuixColors.TextMutedDark,
    surfaceContainerLowest = MiuixColors.CardDark,
    surfaceContainerLow = MiuixColors.CardDark,
    surfaceContainer = MiuixColors.InputDark,
    surfaceContainerHigh = MiuixColors.SurfaceHighDark,
    surfaceContainerHighest = MiuixColors.InputDark,
    outline = Color(0xFF3E3E42),
    outlineVariant = MiuixColors.DividerDark,
    error = MiuixColors.ErrorDark,
    onError = Color(0xFF3B1214),
    errorContainer = MiuixColors.ErrorBgDark,
    onErrorContainer = MiuixColors.ErrorFgDark,
)

@Composable
fun JaptPocketTheme(
    darkMode: DarkMode = DarkMode.LIGHT,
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
    @Suppress("UNUSED_PARAMETER") preset: ThemePreset,
    dark: Boolean,
    @Suppress("UNUSED_PARAMETER") variant: SchemeVariant = SchemeVariant.TONAL_SPOT,
): ColorScheme {
    return remember(dark) {
        if (dark) MiuixDarkColorScheme else MiuixLightColorScheme
    }
}
