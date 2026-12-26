@file:OptIn(ExperimentalTextApi::class)

package com.japt.pocket.v2.core.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 原生精工·松石青设计令牌（基于 Material 3）：
 * 微暖灰画布（#F4F3F0）/ 深炭黑深色（#0D1112）+ 纯白 0.5dp 精工细边表面 + 沉稳松石青主强调（#0F766E / #2DD4BF）。
 */
object MiuixColors {
    val Blue = Color(0xFF0F766E)
    val BlueDarkMode = Color(0xFF2DD4BF)
    val HeroBlueBg = Color(0xFFE3F2F0)
    val HeroBlueFg = Color(0xFF0B4F4A)
    val HeroBlueBgDark = Color(0xFF103230)
    val HeroBlueFgDark = Color(0xFF99F6E4)

    val CanvasLight = Color(0xFFF4F3F0)
    val CardLight = Color(0xFFFFFFFF)
    val InputLight = Color(0xFFECEAE4)
    val SurfaceHighLight = Color(0xFFE3E0D8)
    val TextPrimaryLight = Color(0xFF17191C)
    val TextMutedLight = Color(0xFF666A71)
    val DividerLight = Color(0xFFE5E2DC)

    val Green = Color(0xFF15803D)
    val GreenBgLight = Color(0xFFE8F6ED)
    val GreenFgLight = Color(0xFF146C34)
    val GreenDark = Color(0xFF34D399)
    val GreenBgDark = Color(0xFF112C20)
    val GreenFgDark = Color(0xFF86EFAC)

    val ErrorLight = Color(0xFFC83232)
    val ErrorBgLight = Color(0xFFFCEAEA)
    val ErrorFgLight = Color(0xFF8E1F1F)
    val ErrorDark = Color(0xFFF87171)
    val ErrorBgDark = Color(0xFF38181A)
    val ErrorFgDark = Color(0xFFFECACA)

    val CanvasDark = Color(0xFF0D1112)
    val CardDark = Color(0xFF161B1D)
    val InputDark = Color(0xFF1F2629)
    val SurfaceHighDark = Color(0xFF283135)
    val TextPrimaryDark = Color(0xFFF1F3F2)
    val TextMutedDark = Color(0xFF91999D)
    val DividerDark = Color(0xFF262E31)

    // 液态玻璃主题画布与玻璃容器基色（协调的浅青雾 / 深松石夜底色，兼容所有对比度判定）
    val GlassCanvasLight = Color(0xFFEEF4F3)
    val GlassCardLight = Color(0xFFFFFFFF)
    val GlassInputLight = Color(0xFFE4EEEC)
    val GlassSurfaceHighLight = Color(0xFFD8E6E4)
    val GlassDividerLight = Color(0xFFCEDEDB)

    val GlassCanvasDark = Color(0xFF081011)
    val GlassCardDark = Color(0xFF142124)
    val GlassInputDark = Color(0xFF1B2B2F)
    val GlassSurfaceHighDark = Color(0xFF23373C)
    val GlassDividerDark = Color(0xFF233539)
}

/**
 * 全应用圆角刻度。嵌套表面使用 [concentric]，即内圆角 = 外圆角 − 内边距，
 * 让内外两圈弧线共享同一个圆心，而不是随手填一个近似值。
 */
object AppRadii {
    val Micro = 5.dp
    val Fine = 8.dp
    val Badge = 10.dp
    val Control = 12.dp
    val Nested = 14.dp
    val Container = 16.dp
    val Card = 18.dp
    val Hero = 20.dp
    val Artwork = 22.dp
    val Modal = 24.dp
    val Sheet = 28.dp
    val Pill = 999.dp

    fun inner(outer: Dp, inset: Dp): Dp = (outer - inset).coerceAtLeast(0.dp)

    fun concentric(outer: Dp, inset: Dp): RoundedCornerShape =
        RoundedCornerShape(inner(outer, inset))
}

/** Miuix 大圆角规范：卡片 18dp、顶部 Hero 卡片 20dp、按钮与输入框 12dp。 */
val JaptShapes = Shapes(
    extraSmall = RoundedCornerShape(AppRadii.Badge),
    small = RoundedCornerShape(AppRadii.Control),
    medium = RoundedCornerShape(AppRadii.Container),
    large = RoundedCornerShape(AppRadii.Card),
    extraLarge = RoundedCornerShape(AppRadii.Hero),
)

/**
 * 克制的表面层级：普通卡片只抬升一点；大面积 Hero 卡保持平整，避免 Material 默认
 * 深灰投影弄脏渐变与插画，由圆角、留白和图文层次提供清晰度。
 */
object AppElevation {
    /** 普通卡片和输入/次要按钮，只比画布抬升一档。 */
    val Card = 1.dp
    val Control = 1.dp
    /** 聚焦的输入控件用略高的投影代替描边。 */
    val ControlFocused = 4.dp
    /** 浮层、拖拽中的元素。 */
    val Floating = 6.dp
    val Hero = 0.dp
}

/**
 * 带投影的卡片必须使用不透明底色，否则系统会在半透明背景下面投出阴影，
 * 在圆角内侧形成一圈像“加粗描边”的脏边。这里把半透明色预先合成到页面底色。
 */
fun Color.opaqueCardColor(surface: Color): Color =
    if (alpha >= 1f) this else compositeOver(surface)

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
    val CardRadius = AppRadii.Card
    val HeroRadius = AppRadii.Hero
    val ButtonRadius = AppRadii.Control
    val InputRadius = AppRadii.Control
}

private val BaseTypography = Typography()
private val TabularDigits = "tnum"
private val BalancedTitleBreak = LineBreak.Heading

val JaptTypography = Typography(
    displaySmall = BaseTypography.displaySmall.copy(
        fontSize = 32.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.5).sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = TabularDigits,
        lineBreak = BalancedTitleBreak,
    ),
    headlineMedium = BaseTypography.headlineMedium.copy(
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.4).sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = TabularDigits,
        lineBreak = BalancedTitleBreak,
    ),
    headlineSmall = BaseTypography.headlineSmall.copy(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = TabularDigits,
        lineBreak = BalancedTitleBreak,
    ),
    titleLarge = BaseTypography.titleLarge.copy(
        fontSize = 20.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.2).sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = TabularDigits,
        lineBreak = BalancedTitleBreak,
    ),
    titleMedium = BaseTypography.titleMedium.copy(
        fontSize = 16.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = TabularDigits,
        lineBreak = BalancedTitleBreak,
    ),
    titleSmall = BaseTypography.titleSmall.copy(
        fontSize = 15.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = TabularDigits,
        lineBreak = BalancedTitleBreak,
    ),
    bodyLarge = BaseTypography.bodyLarge.copy(
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = TabularDigits,
    ),
    bodyMedium = BaseTypography.bodyMedium.copy(
        fontSize = 14.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = TabularDigits,
    ),
    bodySmall = BaseTypography.bodySmall.copy(
        fontSize = 13.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = TabularDigits,
    ),
    labelLarge = BaseTypography.labelLarge.copy(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = TabularDigits,
    ),
    labelMedium = BaseTypography.labelMedium.copy(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = TabularDigits,
    ),
    labelSmall = BaseTypography.labelSmall.copy(
        fontSize = 11.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = TabularDigits,
    ),
)

/** 为余额、绩点、倒计时、时间等数字开启等宽对齐（tabular figures）。 */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = TabularDigits)

/** 供页面内自绘标题使用：数字等宽 + 标题级平衡断行。 */
fun TextStyle.balancedHeading(): TextStyle = copy(
    fontFeatureSettings = TabularDigits,
    lineBreak = BalancedTitleBreak,
)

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
    outline = Color(0xFFD5D2CB),
    outlineVariant = MiuixColors.DividerLight,
    error = MiuixColors.ErrorLight,
    onError = Color.White,
    errorContainer = MiuixColors.ErrorBgLight,
    onErrorContainer = MiuixColors.ErrorFgLight,
)

private val MiuixDarkColorScheme = darkColorScheme(
    primary = MiuixColors.BlueDarkMode,
    onPrimary = Color(0xFF062523),
    primaryContainer = MiuixColors.HeroBlueBgDark,
    onPrimaryContainer = MiuixColors.HeroBlueFgDark,
    secondary = MiuixColors.BlueDarkMode,
    onSecondary = Color(0xFF062523),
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

private val LiquidGlassLightColorScheme = MiuixLightColorScheme.copy(
    background = MiuixColors.GlassCanvasLight,
    surface = MiuixColors.GlassCanvasLight,
    surfaceVariant = MiuixColors.GlassInputLight,
    surfaceContainerLowest = MiuixColors.GlassCardLight,
    surfaceContainerLow = MiuixColors.GlassCardLight,
    surfaceContainer = MiuixColors.GlassInputLight,
    surfaceContainerHigh = MiuixColors.GlassSurfaceHighLight,
    surfaceContainerHighest = MiuixColors.GlassInputLight,
    outlineVariant = MiuixColors.GlassDividerLight,
)

private val LiquidGlassDarkColorScheme = MiuixDarkColorScheme.copy(
    background = MiuixColors.GlassCanvasDark,
    surface = MiuixColors.GlassCanvasDark,
    surfaceVariant = MiuixColors.GlassCardDark,
    surfaceContainerLowest = MiuixColors.GlassCardDark,
    surfaceContainerLow = MiuixColors.GlassCardDark,
    surfaceContainer = MiuixColors.GlassInputDark,
    surfaceContainerHigh = MiuixColors.GlassSurfaceHighDark,
    surfaceContainerHighest = MiuixColors.GlassInputDark,
    outlineVariant = MiuixColors.GlassDividerDark,
)

@Composable
fun JaptPocketTheme(
    darkMode: DarkMode = DarkMode.LIGHT,
    preset: ThemePreset = ThemePreset.BLUE,
    variant: SchemeVariant = SchemeVariant.TONAL_SPOT,
    accentEnabled: Boolean = false,
    visualStyle: VisualStyle = VisualStyle.MIUIX,
    content: @Composable () -> Unit,
) {
    val dark = when (darkMode) {
        DarkMode.SYSTEM -> isSystemInDarkTheme()
        DarkMode.LIGHT -> false
        DarkMode.DARK -> true
    }
    val scheme = rememberAppColorScheme(
        preset = preset,
        dark = dark,
        variant = variant,
        accentEnabled = accentEnabled,
        visualStyle = visualStyle,
    )
    val reduceMotion = observeReduceMotionSystemSetting()
    CompositionLocalProvider(
        LocalReduceMotion provides reduceMotion,
        LocalVisualStyle provides visualStyle,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = JaptTypography,
            shapes = JaptShapes,
            content = content,
        )
    }
}

@Composable
fun rememberAppColorScheme(
    preset: ThemePreset,
    dark: Boolean,
    variant: SchemeVariant = SchemeVariant.TONAL_SPOT,
    accentEnabled: Boolean = false,
    visualStyle: VisualStyle = VisualStyle.MIUIX,
): ColorScheme {
    val base = remember(dark, visualStyle) {
        when (visualStyle) {
            VisualStyle.MIUIX -> if (dark) MiuixDarkColorScheme else MiuixLightColorScheme
            VisualStyle.LIQUID_GLASS -> if (dark) LiquidGlassDarkColorScheme else LiquidGlassLightColorScheme
        }
    }
    if (!accentEnabled) return base

    val context = LocalContext.current
    // DYNAMIC 没有固定种子：从系统壁纸配色取主色作为种子，再套用用户选定的变体。
    val dynamicSeed = remember(context, dark) {
        val dynamic = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dynamic.primary.toArgb()
    }
    val seedArgb = preset.seedArgb ?: dynamicSeed
    val accent = remember(seedArgb, dark, variant) {
        MaterialYouScheme.fromSeed(seedArgb = seedArgb, dark = dark, variant = variant)
    }
    return remember(base, accent) { applyAccentRoles(base, accent) }
}

/**
 * 只替换强调色及其配套前景/容器角色；底、卡片、错误色、绿色 tertiary 等仍沿用 Miuix 固定令牌。
 * 独立成纯函数，便于单测验证“关闭强调色时不变、开启时只改这些角色”。
 */
fun applyAccentRoles(base: ColorScheme, accent: ColorScheme): ColorScheme = base.copy(
    primary = accent.primary,
    onPrimary = accent.onPrimary,
    primaryContainer = accent.primaryContainer,
    onPrimaryContainer = accent.onPrimaryContainer,
    inversePrimary = accent.inversePrimary,
    secondary = accent.secondary,
    onSecondary = accent.onSecondary,
    secondaryContainer = accent.secondaryContainer,
    onSecondaryContainer = accent.onSecondaryContainer,
)
